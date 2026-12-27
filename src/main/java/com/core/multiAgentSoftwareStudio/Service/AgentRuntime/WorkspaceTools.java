package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolDefinition;
import com.core.multiAgentSoftwareStudio.Service.Verification.ProjectVerificationService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * V2 极简 7 通用工作区工具集（单模式连续开发）：
 * list_files / search_code / read_file / write_file / edit_file / bash / finish。
 */
@Service
public class WorkspaceTools {
    private static final int MAX_LIST_FILES = 300;
    private static final int MAX_SEARCH_MATCHES = 50;
    private static final int DEFAULT_READ_LINES = 250;
    private static final int MAX_READ_CHARS = 10_000;
    private static final int MAX_BASH_OUTPUT_CHARS = 8_000;
    private static final long MAX_SEARCH_FILE_BYTES = 1_048_576L;
    private static final Set<String> IGNORED_DIRS = Set.of(
            "target", ".git", ".software-studio", ".idea", "node_modules", ".mvn");
    private static final Set<String> READABLE_PLANNING_DOCS = Set.of(
            "user-request.md", "prd.json", "prd.md", "design.json", "overall-design.json",
            "project-spec.md", "planning-overview.md", "architecture.json", "contract.json",
            "scaffold-spec.json", "scaffold-build.json", "delivery-report.md");

    private final DockerSandboxService sandbox;
    private final ProjectVerificationService verificationService;
    private final ObjectMapper mapper;
    private final List<ToolDefinition> definitions;

    public WorkspaceTools(DockerSandboxService sandbox,
                          ProjectVerificationService verificationService,
                          ObjectMapper mapper) {
        this.sandbox = sandbox;
        this.verificationService = verificationService;
        this.mapper = mapper;
        this.definitions = buildDefinitions();
    }

    public List<ToolDefinition> definitions() {
        return definitions;
    }

    public boolean isReadOnlyTool(String name) {
        return "list_files".equals(name) || "search_code".equals(name) || "read_file".equals(name);
    }

    /** 识别纯只读探查调用（含未执行构建/测试且未修改工作区的只读 bash，防止 ls/cat/javap 绕过停滞保护）。 */
    public boolean isInspectionOnlyCall(ToolCall call, String result) {
        if (call == null || isReadOnlyTool(call.name())) {
            return true;
        }
        if (!"bash".equals(call.name())) {
            return false;
        }
        if (result != null && result.contains("\"changedFiles\"")) {
            return false;
        }
        String command = extractBashCommand(call.arguments()).toLowerCase(Locale.ROOT);
        return !command.matches("(?s).*\\b(mvn|javac|java|rm|mv|cp|mkdir|touch)\\b.*");
    }

    private String extractBashCommand(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return "";
        }
        try {
            return mapper.readTree(rawArgs).path("command").asText("");
        } catch (Exception ignored) {
            return rawArgs;
        }
    }

    public String execute(DevelopmentSession session, ToolCall call) {
        if (call == null || call.name() == null || call.name().isBlank()) {
            return jsonError("INVALID_TOOL_CALL", "Tool name is missing.");
        }
        JsonNode args;
        try {
            args = call.arguments() == null || call.arguments().isBlank()
                    ? mapper.createObjectNode()
                    : mapper.readTree(call.arguments());
            if (!args.isObject()) {
                return jsonError("INVALID_ARGUMENTS", "Tool arguments must be a JSON object.");
            }
        } catch (Exception e) {
            return jsonError("INVALID_ARGUMENTS", "Failed to parse tool JSON arguments: " + e.getMessage());
        }

        return switch (call.name()) {
            case "list_files" -> listFiles(session, args);
            case "search_code" -> searchCode(session, args);
            case "read_file" -> readFile(session, args);
            case "write_file" -> writeFile(session, args);
            case "edit_file" -> editFile(session, args);
            case "bash" -> runBash(session, args);
            case "finish" -> finish(session, args);
            default -> jsonError("UNKNOWN_TOOL", "Unknown tool: " + call.name());
        };
    }

    /** 列出项目相对路径，自动过滤构建与元数据目录。 */
    private String listFiles(DevelopmentSession session, JsonNode args) {
        String subPath = args.path("path").asText("").trim();
        Path base = session.projectRoot();
        if (!subPath.isBlank()) {
            Path resolved = resolveReadablePath(session.projectRoot(), subPath, false);
            if (resolved == null) {
                return jsonError("INVALID_PATH", "Path escapes workspace or is disallowed: " + subPath);
            }
            if (!Files.exists(resolved)) {
                return jsonError("NOT_FOUND", "Directory does not exist: " + subPath);
            }
            base = resolved;
        }
        List<String> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(base)) {
            walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .map(p -> normalizeRelative(session.projectRoot().relativize(p)))
                    .filter(this::isProjectFile)
                    .sorted()
                    .forEach(files::add);
        } catch (IOException e) {
            return jsonError("IO_ERROR", "Unable to list files: " + e.getMessage());
        }
        boolean truncated = files.size() > MAX_LIST_FILES;
        List<String> slice = truncated ? files.subList(0, MAX_LIST_FILES) : files;
        ObjectNode result = mapper.createObjectNode();
        result.put("totalFiles", files.size());
        result.put("truncated", truncated);
        ArrayNode arr = result.putArray("files");
        slice.forEach(arr::add);
        return result.toString();
    }

    /** 在项目源码中按文本检索命中行。 */
    private String searchCode(DevelopmentSession session, JsonNode args) {
        String query = args.path("query").asText("");
        if (query.isBlank()) {
            return jsonError("INVALID_ARGUMENTS", "query must not be blank.");
        }
        String glob = args.path("glob").asText("").trim();
        PathMatcher matcher = glob.isBlank() ? null : FileSystems.getDefault().getPathMatcher("glob:" + glob);
        List<String> matches = new ArrayList<>();
        boolean truncated = false;
        try (Stream<Path> walk = Files.walk(session.projectRoot())) {
            List<Path> candidates = walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> isProjectFile(normalizeRelative(session.projectRoot().relativize(p))))
                    .sorted()
                    .toList();
            for (Path file : candidates) {
                String rel = normalizeRelative(session.projectRoot().relativize(file));
                if (matcher != null && !matcher.matches(Path.of(rel))
                        && !matcher.matches(file.getFileName())) {
                    continue;
                }
                if (Files.size(file) > MAX_SEARCH_FILE_BYTES) {
                    continue;
                }
                String content = readTextSafely(file);
                if (content == null) {
                    continue;
                }
                String[] lines = content.split("\r?\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    if (lines[i].contains(query)) {
                        String snippet = lines[i].trim();
                        if (snippet.length() > 220) {
                            snippet = snippet.substring(0, 220) + "...";
                        }
                        matches.add(rel + ":" + (i + 1) + ": " + snippet);
                        if (matches.size() >= MAX_SEARCH_MATCHES) {
                            truncated = true;
                            break;
                        }
                    }
                }
                if (truncated) break;
            }
        } catch (IOException e) {
            return jsonError("IO_ERROR", "Search failed: " + e.getMessage());
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("matchCount", matches.size());
        result.put("truncated", truncated);
        ArrayNode arr = result.putArray("matches");
        matches.forEach(arr::add);
        return result.toString();
    }

    /** 按行读取单个文件（带 1-based 行号），允许只读查看 .software-studio/ 规划白名单文件。 */
    private String readFile(DevelopmentSession session, JsonNode args) {
        String rawPath = args.path("path").asText("").trim();
        if (rawPath.isBlank()) {
            return jsonError("INVALID_ARGUMENTS", "path is required.");
        }
        Path target = resolveReadablePath(session.projectRoot(), rawPath, true);
        if (target == null) {
            return jsonError("INVALID_PATH", "Path is disallowed or escapes workspace: " + rawPath);
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return jsonError("NOT_FOUND", "File does not exist: " + rawPath);
        }
        String content = readTextSafely(target);
        if (content == null) {
            return jsonError("UNREADABLE_FILE", "File is binary or unreadable as UTF-8: " + rawPath);
        }
        String[] lines = content.split("\r?\n", -1);
        int totalLines = lines.length;
        int startLine = Math.max(1, args.path("startLine").asInt(1));
        int requestedEnd = args.path("endLine").asInt(startLine + DEFAULT_READ_LINES - 1);
        int endLine = Math.min(totalLines, Math.max(startLine, requestedEnd));

        StringBuilder numbered = new StringBuilder();
        int actualEnd = startLine - 1;
        boolean charTruncated = false;
        for (int line = startLine; line <= endLine; line++) {
            String row = line + "| " + lines[line - 1] + "\n";
            if (numbered.length() + row.length() > MAX_READ_CHARS && actualEnd >= startLine) {
                charTruncated = true;
                break;
            }
            numbered.append(row);
            actualEnd = line;
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("path", normalizeRelative(session.projectRoot().relativize(target)));
        result.put("startLine", startLine);
        result.put("endLine", Math.max(startLine, actualEnd));
        result.put("totalLines", totalLines);
        result.put("truncated", charTruncated || actualEnd < totalLines);
        result.put("content", numbered.toString());
        return result.toString();
    }

    /** 新建文件或整文件覆写；自动创建父目录、原子落盘并禁止写入元数据/构建目录。 */
    private String writeFile(DevelopmentSession session, JsonNode args) {
        String rawPath = args.path("path").asText("").trim();
        if (rawPath.isBlank()) {
            return jsonError("INVALID_ARGUMENTS", "path is required.");
        }
        if (!args.has("content") || args.path("content").isNull()) {
            return jsonError("INVALID_ARGUMENTS", "content is required.");
        }
        Path target = resolveWritablePath(session.projectRoot(), rawPath);
        if (target == null) {
            return jsonError("INVALID_PATH", "Cannot write to protected or out-of-workspace path: " + rawPath);
        }
        String content = args.path("content").asText("");
        try {
            writeAtomic(target, content);
            String rel = normalizeRelative(session.projectRoot().relativize(target));
            session.recordWrite(rel);
            ObjectNode result = mapper.createObjectNode();
            result.put("status", "OK");
            result.put("path", rel);
            result.put("lines", content.isEmpty() ? 0 : content.split("\r?\n", -1).length);
            result.put("bytes", content.getBytes(StandardCharsets.UTF_8).length);
            return result.toString();
        } catch (IOException e) {
            return jsonError("IO_ERROR", "Failed to write file " + rawPath + ": " + e.getMessage());
        }
    }

    /** 精确局部文本替换（单条或批量），自动兼容 CRLF/LF、要求唯一匹配、零哈希要求、全组原子落盘。 */
    private String editFile(DevelopmentSession session, JsonNode args) {
        String rawPath = args.path("path").asText("").trim();
        if (rawPath.isBlank()) {
            return jsonError("INVALID_ARGUMENTS", "path is required.");
        }
        Path target = resolveWritablePath(session.projectRoot(), rawPath);
        if (target == null) {
            return jsonError("INVALID_PATH", "Cannot edit protected or out-of-workspace path: " + rawPath);
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return jsonError("NOT_FOUND", "File does not exist (use write_file to create it): " + rawPath);
        }

        List<EditPair> pairs = parseEditPairs(args);
        if (pairs == null || pairs.isEmpty()) {
            return jsonError("INVALID_ARGUMENTS",
                    "Provide either {path, oldText, newText} or {path, edits: [{oldText, newText}]}.");
        }

        try {
            String original = Files.readString(target, StandardCharsets.UTF_8);
            boolean useCrlf = detectCrlf(original);
            String working = original.replace("\r\n", "\n");

            for (int i = 0; i < pairs.size(); i++) {
                EditPair pair = pairs.get(i);
                String oldNorm = pair.oldText().replace("\r\n", "\n");
                String newNorm = pair.newText().replace("\r\n", "\n");
                if (oldNorm.isEmpty()) {
                    return jsonError("INVALID_EDIT", "Edit #" + (i + 1) + " has empty oldText.");
                }
                int count = countOccurrences(working, oldNorm);
                if (count == 0) {
                    return jsonError("TEXT_NOT_FOUND",
                            "Edit #" + (i + 1) + " oldText was not found in " + rawPath
                                    + ". Read the file with read_file to inspect exact surrounding lines.");
                }
                if (count > 1) {
                    return jsonError("AMBIGUOUS_MATCH",
                            "Edit #" + (i + 1) + " oldText matched " + count + " locations in " + rawPath
                                    + ". Include a few more surrounding lines so it matches uniquely.");
                }
                int idx = working.indexOf(oldNorm);
                working = working.substring(0, idx) + newNorm + working.substring(idx + oldNorm.length());
            }

            String finalText = useCrlf ? working.replace("\n", "\r\n") : working;
            writeAtomic(target, finalText);
            String rel = normalizeRelative(session.projectRoot().relativize(target));
            session.recordWrite(rel);
            ObjectNode result = mapper.createObjectNode();
            result.put("status", "OK");
            result.put("path", rel);
            result.put("appliedEdits", pairs.size());
            return result.toString();
        } catch (IOException e) {
            return jsonError("IO_ERROR", "Failed to edit file " + rawPath + ": " + e.getMessage());
        }
    }

    /** 在断网非 root 持久容器中执行命令（如 mvn test），绝不泄露宿主机 Windows 路径。 */
    private String runBash(DevelopmentSession session, JsonNode args) {
        String command = args.path("command").asText("").trim();
        if (command.isBlank()) {
            return jsonError("INVALID_ARGUMENTS", "command is required.");
        }
        String rawCwd = args.path("cwd").asText("").trim();
        String containerCwd = resolveContainerCwd(rawCwd);
        if (containerCwd == null) {
            return jsonError("INVALID_CWD", "cwd must stay within /workspace: " + rawCwd);
        }
        int timeoutSeconds = Math.max(5, Math.min(180, args.path("timeoutSeconds").asInt(120)));

        try {
            if (session.shell() == null || session.shell().closed()) {
                session.setShell(sandbox.startWorkspaceShell(session.projectRoot()));
            }
            var beforeReports = SurefireFailureFeedback.snapshot(session.projectRoot());
            Map<String, String> beforeFiles = snapshotWorkspace(session.projectRoot());

            DockerSandboxService.WorkspaceCommandResult cmdResult = sandbox.runWorkspaceCommand(
                    session.shell(), command, containerCwd, timeoutSeconds * 1_000L);

            Map<String, String> afterFiles = snapshotWorkspace(session.projectRoot());
            List<String> changed = diffSnapshots(beforeFiles, afterFiles);
            changed.forEach(session::recordWrite);

            String surefire = SurefireFailureFeedback.read(session.projectRoot(), beforeReports);
            var exec = cmdResult.execution();
            ObjectNode out = mapper.createObjectNode();
            out.put("exitCode", exec.exitCode() == null ? -1 : exec.exitCode());
            out.put("timedOut", exec.timedOut());
            out.put("durationMillis", exec.durationMillis());
            if (exec.infrastructureError() != null && !exec.infrastructureError().isBlank()) {
                out.put("infrastructureError", exec.infrastructureError());
            }
            out.put("output", boundText(exec.output(), MAX_BASH_OUTPUT_CHARS));
            if (!surefire.isBlank()) {
                out.put("surefireFailures", surefire);
            }
            String lowerCmd = command.toLowerCase(Locale.ROOT);
            if (exec.timedOut() && lowerCmd.contains("mvn")) {
                out.put("hint", "Maven command timed out. Check for infinite loops or blocking waits in tests, add strict iteration bounds or JUnit @Timeout, and isolate with -Dtest=ClassName.");
            } else if ((exec.exitCode() == null || exec.exitCode() != 0)
                    && lowerCmd.contains("mvn") && lowerCmd.contains("grep")) {
                out.put("hint", "Maven output was piped through grep, which often hides javac symbol/location lines and assertion details. Re-run plain 'mvn -o -B -ntp -llr test-compile' or 'mvn -o -B -ntp -llr -Dtest=...' without grep.");
            }
            if (!changed.isEmpty()) {
                ArrayNode changedNode = out.putArray("changedFiles");
                changed.forEach(changedNode::add);
            }
            return out.toString();
        } catch (RuntimeException e) {
            return jsonError("SANDBOX_ERROR", "Command execution failed: " + e.getMessage());
        }
    }

    /** 声明交付并触发平台权威独立快照验证；仅通过才标记会话完成。 */
    private String finish(DevelopmentSession session, JsonNode args) {
        String summary = args.path("summary").asText("").trim();
        if (summary.isBlank()) {
            summary = "Development completed.";
        }
        return runFinalVerification(session, summary);
    }

    /** 供 finish 工具与纯文本结束共用：在独立快照上执行三门禁权威验证并回传清晰诊断。 */
    public String runFinalVerification(DevelopmentSession session, String summary) {
        ProjectVerificationService.VerificationReport result =
                verificationService.verifyFinal(session, summary);
        ObjectNode out = mapper.createObjectNode();
        out.put("status", result.status());
        out.put("allowCompletion", result.allowCompletion());
        out.put("sourceHash", result.sourceHash());
        out.put("buildStatus", result.build().status().name());
        out.put("testStatus", result.test().status().name());
        out.put("businessTestsPresent", result.businessTestsPresent());
        out.put("runtimeSmokePassed", result.smokePassed());
        out.put("runtimeSmoke", result.smokeSummary());
        if (result.allowCompletion()) {
            session.complete(summary);
            out.put("message", "Final verification passed (build + business tests + Spring Boot startup smoke). Delivery is complete.");
        } else {
            String diagnostics = result.failureDiagnostics();
            session.recordCheckpoint(result.sourceHash(), false, diagnostics);
            out.put("diagnostics", boundText(diagnostics, MAX_BASH_OUTPUT_CHARS));
            out.put("message", "Final verification failed. Fix all reported issues and call finish again.");
        }
        return out.toString();
    }

    public static Map<String, String> snapshotWorkspace(Path root) {
        Map<String, String> snapshot = new LinkedHashMap<>();
        if (root == null || !Files.isDirectory(root)) {
            return snapshot;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .forEach(p -> {
                        String rel = normalizeRelative(root.relativize(p));
                        if (!isIgnoredPath(rel)) {
                            snapshot.put(rel, sha256(p));
                        }
                    });
        } catch (IOException ignored) {
            // 仅作变更检测辅助
        }
        return snapshot;
    }

    private List<String> diffSnapshots(Map<String, String> before, Map<String, String> after) {
        List<String> changed = new ArrayList<>();
        for (var entry : after.entrySet()) {
            if (!entry.getValue().equals(before.get(entry.getKey()))) {
                changed.add(entry.getKey());
            }
        }
        for (String removed : before.keySet()) {
            if (!after.containsKey(removed)) {
                changed.add(removed);
            }
        }
        changed.sort(String::compareTo);
        return changed;
    }

    private Path resolveReadablePath(Path root, String rawPath, boolean allowPlanningDocs) {
        String normalized = rawPath.replace('\\', '/').replaceFirst("^\\./", "");
        if (normalized.isBlank() || normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            return null;
        }
        Path candidate = root.resolve(normalized).normalize();
        if (!candidate.startsWith(root)) {
            return null;
        }
        String rel = normalizeRelative(root.relativize(candidate));
        if (rel.startsWith(".software-studio/")) {
            if (!allowPlanningDocs) return null;
            String docName = rel.substring(".software-studio/".length());
            if (!READABLE_PLANNING_DOCS.contains(docName)) return null;
        } else if (isIgnoredPath(rel)) {
            return null;
        }
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (Files.isSymbolicLink(candidate) || !candidate.toRealPath().startsWith(root.toRealPath())) {
                    return null;
                }
            } catch (IOException e) {
                return null;
            }
        }
        return candidate;
    }

    private Path resolveWritablePath(Path root, String rawPath) {
        String normalized = rawPath.replace('\\', '/').replaceFirst("^\\./", "");
        if (normalized.isBlank() || normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            return null;
        }
        Path candidate = root.resolve(normalized).normalize();
        if (!candidate.startsWith(root) || candidate.equals(root)) {
            return null;
        }
        String rel = normalizeRelative(root.relativize(candidate));
        if (isIgnoredPath(rel)) {
            return null;
        }
        // 拒绝任何现有父目录或目标本身是符号链接逃逸
        try {
            Path realRoot = root.toRealPath();
            Path check = candidate;
            while (check != null && !check.equals(root)) {
                if (Files.exists(check, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(check) || !check.toRealPath().startsWith(realRoot)) {
                        return null;
                    }
                    break;
                }
                check = check.getParent();
            }
        } catch (IOException e) {
            return null;
        }
        return candidate;
    }

    private String resolveContainerCwd(String rawCwd) {
        if (rawCwd == null || rawCwd.isBlank() || ".".equals(rawCwd) || "/workspace".equals(rawCwd)) {
            return "/workspace";
        }
        String normalized = rawCwd.replace('\\', '/');
        if (normalized.matches("^[A-Za-z]:.*") || normalized.contains("..")) {
            return null;
        }
        if (normalized.startsWith("/workspace/")) {
            return normalized;
        }
        if (normalized.startsWith("/")) {
            return null;
        }
        return "/workspace/" + normalized.replaceFirst("^\\./", "");
    }

    private List<EditPair> parseEditPairs(JsonNode args) {
        List<EditPair> list = new ArrayList<>();
        if (args.has("edits") && args.path("edits").isArray()) {
            for (JsonNode item : args.path("edits")) {
                if (!item.isObject() || !item.has("oldText") || !item.has("newText")) {
                    return null;
                }
                list.add(new EditPair(item.path("oldText").asText(""), item.path("newText").asText("")));
            }
            return list;
        }
        if (args.has("oldText") && args.has("newText")) {
            list.add(new EditPair(args.path("oldText").asText(""), args.path("newText").asText("")));
            return list;
        }
        return null;
    }

    private boolean isProjectFile(String rel) {
        return !rel.isBlank() && !isIgnoredPath(rel);
    }

    private static boolean isIgnoredPath(String rel) {
        if (rel == null || rel.isBlank()) return true;
        String firstSegment = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
        return IGNORED_DIRS.contains(firstSegment);
    }

    private static String normalizeRelative(Path rel) {
        return rel.toString().replace('\\', '/');
    }

    private boolean detectCrlf(String content) {
        int crlf = countOccurrences(content, "\r\n");
        int lf = countOccurrences(content, "\n") - crlf;
        return crlf > 0 && crlf >= lf;
    }

    private int countOccurrences(String text, String needle) {
        if (needle.isEmpty()) return 0;
        int count = 0;
        int pos = 0;
        while ((pos = text.indexOf(needle, pos)) >= 0) {
            count++;
            pos += needle.length();
        }
        return count;
    }

    private String readTextSafely(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            for (int i = 0; i < Math.min(bytes.length, 4096); i++) {
                if (bytes[i] == 0) return null; // 二进制文件
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private void writeAtomic(Path target, String content) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String sha256(Path file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(Files.readAllBytes(file)));
        } catch (Exception e) {
            return "";
        }
    }

    private String boundText(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        int head = Math.max(1, maxChars / 3);
        int tail = Math.max(1, maxChars - head - 80);
        return text.substring(0, head)
                + "\n... [middle truncated; " + text.length() + " chars total] ...\n"
                + text.substring(text.length() - tail);
    }

    private String jsonError(String code, String message) {
        ObjectNode node = mapper.createObjectNode();
        node.put("error", code);
        node.put("message", message == null ? "" : message);
        return node.toString();
    }

    private List<ToolDefinition> buildDefinitions() {
        List<ToolDefinition> defs = new ArrayList<>();
        defs.add(def("list_files",
                "List project files (excludes target/, .git/, .software-studio/).",
                schema(List.of(), "path", "string", "Optional relative subdirectory.")));
        defs.add(def("search_code",
                "Search text across project files and return matching path:line snippets.",
                schema(List.of("query"),
                        "query", "string", "Exact text to search for.",
                        "glob", "string", "Optional file glob filter such as '*.java' or '*.js'.")));
        defs.add(def("read_file",
                "Read a file with 1-based line numbers (default 250 lines). Also supports read-only .software-studio/ planning docs.",
                schema(List.of("path"),
                        "path", "string", "Project-relative file path.",
                        "startLine", "integer", "1-based start line (default 1).",
                        "endLine", "integer", "1-based inclusive end line.")));
        defs.add(def("write_file",
                "Create a new file or overwrite an existing file completely. Automatically creates parent directories.",
                schema(List.of("path", "content"),
                        "path", "string", "Project-relative file path.",
                        "content", "string", "Complete file content.")));
        defs.add(def("edit_file",
                "Edit an existing file via exact unique text replacement (no hash required). Supports single {oldText, newText} or batch {edits:[{oldText,newText}]}.",
                editFileSchema()));
        defs.add(def("bash",
                "Run a shell command in the isolated offline Maven/Java 17 container (e.g. 'mvn -o -B -ntp -llr test-compile' or 'mvn -o -B -ntp -llr -Dtest=MyTest test'). Do NOT pipe mvn output through grep (it hides javac error lines); use read_file/search_code instead of bash cat/sed/grep.",
                schema(List.of("command"),
                        "command", "string", "Shell command to execute.",
                        "cwd", "string", "Optional relative directory inside /workspace.",
                        "timeoutSeconds", "integer", "Timeout in seconds (5-180, default 120).")));
        defs.add(def("finish",
                "Declare that implementation, business tests, and README.md are complete. Triggers authoritative isolated verification (build, tests, runtime checks).",
                schema(List.of("summary"),
                        "summary", "string", "Brief summary of implemented features and verification performed.")));
        return List.copyOf(defs);
    }

    private ToolDefinition def(String name, String description, ObjectNode parameters) {
        return new ToolDefinition(name, description, parameters);
    }

    private ObjectNode schema(List<String> required, String... props) {
        ObjectNode root = mapper.createObjectNode();
        root.put("type", "object");
        ObjectNode properties = root.putObject("properties");
        for (int i = 0; i + 2 < props.length; i += 3) {
            ObjectNode prop = properties.putObject(props[i]);
            prop.put("type", props[i + 1]);
            prop.put("description", props[i + 2]);
        }
        ArrayNode req = root.putArray("required");
        required.forEach(req::add);
        return root;
    }

    private ObjectNode editFileSchema() {
        ObjectNode root = schema(List.of("path"),
                "path", "string", "Existing project-relative file path.",
                "oldText", "string", "Exact existing snippet to replace (must match uniquely).",
                "newText", "string", "Replacement text.");
        ObjectNode editsProp = ((ObjectNode) root.get("properties")).putObject("edits");
        editsProp.put("type", "array");
        editsProp.put("description", "Optional ordered list of {oldText, newText} replacements applied atomically.");
        ObjectNode item = editsProp.putObject("items");
        item.put("type", "object");
        ObjectNode itemProps = item.putObject("properties");
        itemProps.putObject("oldText").put("type", "string");
        itemProps.putObject("newText").put("type", "string");
        ArrayNode itemReq = item.putArray("required");
        itemReq.add("oldText");
        itemReq.add("newText");
        return root;
    }

    private record EditPair(String oldText, String newText) { }
}

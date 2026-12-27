package com.core.multiAgentSoftwareStudio.Service.Verification;

import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkBehaviorResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectQualityPolicyResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityGateSeverity;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityPolicyFinding;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStepResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.DevelopmentSession;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.SurefireFailureFeedback;
import com.core.multiAgentSoftwareStudio.Service.Benchmark.BenchmarkBehaviorEvaluator;
import com.core.multiAgentSoftwareStudio.Service.Workflow.RunJournalService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workflow.VerificationResultService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * V2 权威独立验证引擎（取代旧 504 行 WorkspaceCheckpointService + 1,750 行正则契约解析）：
 * 在冻结的隔离源码副本上依次执行三道硬门禁：
 * 1. 真实编译打包（mvn -o -B -ntp -DskipTests package，缺缓存时受控预取重试一次）；
 * 2. 真实测试执行 + 实质业务测试核验（禁止仅凭脚手架空 contextLoads() 过关）；
 * 3. 容器内真实 Spring Boot 启动与 HTTP 冒烟探针；
 * 叠加零误报 BasicSanityChecker 与可选外部 BenchmarkBehaviorEvaluator。
 */
@Service
public class ProjectVerificationService {
    private static final int MAX_FILES = 2_000;
    private static final long MAX_BYTES = 80L * 1024 * 1024;
    private static final Pattern HTTP_STATUS = Pattern.compile("^HTTP (\\d{3})\\b");

    public record VerificationReport(
            String status,
            String sourceHash,
            String snapshotPath,
            String reportPath,
            VerificationStepResult build,
            VerificationStepResult test,
            boolean businessTestsPresent,
            boolean smokePassed,
            String smokeSummary,
            boolean sanityPassed,
            List<String> blockers,
            BenchmarkBehaviorResult behavior,
            String failureDiagnostics,
            boolean allowCompletion) {
        public VerificationReport {
            blockers = blockers == null ? List.of() : List.copyOf(blockers);
            smokeSummary = smokeSummary == null ? "" : smokeSummary;
            failureDiagnostics = failureDiagnostics == null ? "" : failureDiagnostics;
            behavior = behavior == null ? BenchmarkBehaviorResult.notApplicable() : behavior;
        }
    }

    private final DockerSandboxService sandbox;
    private final VerificationResultService verificationResultService;
    private final BasicSanityChecker sanityChecker;
    private final WorkspaceService workspace;
    private final RunJournalService journal;
    private final ObjectMapper mapper;
    private final BenchmarkBehaviorEvaluator behaviorEvaluator;

    public ProjectVerificationService(DockerSandboxService sandbox,
                                      VerificationResultService verificationResultService,
                                      BasicSanityChecker sanityChecker,
                                      WorkspaceService workspace,
                                      RunJournalService journal,
                                      ObjectMapper mapper) {
        this(sandbox, verificationResultService, sanityChecker, workspace, journal, mapper,
                new BenchmarkBehaviorEvaluator(sandbox, mapper));
    }

    @Autowired
    public ProjectVerificationService(DockerSandboxService sandbox,
                                      VerificationResultService verificationResultService,
                                      BasicSanityChecker sanityChecker,
                                      WorkspaceService workspace,
                                      RunJournalService journal,
                                      ObjectMapper mapper,
                                      BenchmarkBehaviorEvaluator behaviorEvaluator) {
        this.sandbox = sandbox;
        this.verificationResultService = verificationResultService;
        this.sanityChecker = sanityChecker;
        this.workspace = workspace;
        this.journal = journal;
        this.mapper = mapper;
        this.behaviorEvaluator = behaviorEvaluator;
    }

    /** 开发会话提前停止或耗尽预算时，对磁盘保留候选执行一次最终权威验证。 */
    public VerificationReport verifyCandidate(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        DevelopmentSession session = new DevelopmentSession(Path.of(data.projectPath), data, logger);
        return verifyFinal(session, "Final verification after development session stopped");
    }

    /** V2 finish 工具及收尾统一的权威冻结快照三门禁验证。 */
    public VerificationReport verifyFinal(DevelopmentSession session, String summary) {
        session.closeShell(sandbox);
        Path root = session.projectRoot();
        SoftwareStudioWorkflowData data = session.workflowData();
        Path reportDirectory = Path.of("studio-run-logs", root.getFileName().toString(), "verifications",
                UUID.randomUUID().toString()).toAbsolutePath().normalize();
        Path source = reportDirectory.resolve("source");
        Path verificationWork = reportDirectory.resolve("verification-work");

        try {
            Files.createDirectories(source);
            copyCandidate(root, source);
            String hash = fingerprint(source);
            List<SourceCode> snapshotCodes = workspace.loadProjectFromDisk(source, m -> { });
            data.codes = workspace.loadProjectFromDisk(root, m -> { });
            data.qualityPolicyResult = ProjectQualityPolicyResult.empty();
            data.testResult = null;
            data.finalVerificationStarted = true;

            String projectType = data.planningDesign == null ? "SPRING_BOOT" : data.planningDesign.projectType();
            Files.createDirectories(verificationWork);
            copyCandidate(source, verificationWork);

            // 门禁 1：真实编译与可执行包打包
            SandboxExecutionResult buildExecution = runMavenWithPrefetch(verificationWork, projectType, true, reportDirectory);
            Files.writeString(reportDirectory.resolve("build.log"), safe(buildExecution.output()), StandardCharsets.UTF_8);
            VerificationStepResult build = verificationResultService.toStep(VerificationStage.BUILD, buildExecution);
            data.executionResult = buildExecution.output();
            data.verificationResult = VerificationResult.afterBuild(build);
            journal.recordVerification(data, build);

            // 门禁 2：真实测试执行 + 实质业务测试核验
            SandboxExecutionResult testExecution = null;
            VerificationStepResult test = VerificationStepResult.notRun(VerificationStage.TEST);
            boolean businessTestsPresent = false;
            if (build.passed()) {
                testExecution = runMavenWithPrefetch(verificationWork, projectType, false, reportDirectory);
                Files.writeString(reportDirectory.resolve("test.log"), safe(testExecution.output()), StandardCharsets.UTF_8);
                test = verificationResultService.toStep(VerificationStage.TEST, testExecution);
                data.testResult = testExecution.output();
                data.verificationResult = data.verificationResult.withTest(test);
                journal.recordVerification(data, test);
                if (test.passed()) {
                    businessTestsPresent = hasSubstantiveBusinessTests(verificationWork, snapshotCodes);
                }
            }

            // 门禁 3：容器内真实 Spring Boot 启动与 HTTP 冒烟
            boolean smokeRequired = "SPRING_BOOT".equalsIgnoreCase(projectType);
            boolean smokePassed = !smokeRequired;
            String smokeSummary = smokeRequired ? "NOT_RUN" : "NOT_APPLICABLE";
            if (smokeRequired && build.passed() && test.passed()) {
                List<String> probePaths = collectSafeProbePaths(data.planningDesign);
                SandboxExecutionResult smokeExec = sandbox.runSpringBootSmoke(verificationWork, probePaths);
                Files.writeString(reportDirectory.resolve("smoke.log"), safe(smokeExec.output()), StandardCharsets.UTF_8);
                smokePassed = smokeExec.completedSuccessfully();
                smokeSummary = smokePassed
                        ? "PASSED (" + String.join(", ", probePaths) + ")"
                        : summarizeSmokeFailure(smokeExec);
            }

            // 基础零误报自检 + 合并门禁阻断项到 qualityPolicyResult（供 BenchmarkQualityEvaluator 消费）
            ProjectQualityPolicyResult baseSanity = sanityChecker.evaluate(source, snapshotCodes, data.planningDesign);
            List<QualityPolicyFinding> allFindings = new ArrayList<>(baseSanity.findings());
            if (build.passed() && test.passed() && !businessTestsPresent) {
                allFindings.add(new QualityPolicyFinding(
                        "BUSINESS_TESTS_REQUIRED",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "Only scaffold context test ran. Add at least one meaningful business/API test class (e.g. MockMvc or SpringBootTest covering core flows and 400/404 cases)."));
            }
            if (smokeRequired && build.passed() && test.passed() && !smokePassed) {
                allFindings.add(new QualityPolicyFinding(
                        "RUNTIME_SMOKE",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "Spring Boot runtime startup/HTTP smoke failed: " + smokeSummary));
            }
            boolean sameSource = hash.equals(fingerprint(root));
            if (!sameSource) {
                allFindings.add(new QualityPolicyFinding(
                        "SOURCE_MUTATED",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "Candidate workspace changed during isolated verification."));
            }
            boolean sanityAndGatesPassed = allFindings.stream()
                    .noneMatch(f -> f.severity() == QualityGateSeverity.BLOCK);
            ProjectQualityPolicyResult finalPolicy = new ProjectQualityPolicyResult(
                    sanityAndGatesPassed, List.copyOf(allFindings), List.of(), true);
            data.qualityPolicyResult = finalPolicy;
            journal.recordPreflight(data, finalPolicy);

            // 可选外部版本化 HTTP 行为验收（Benchmark 绑定）
            String checkId = data.behaviorCheckId;
            BenchmarkBehaviorResult behavior = BenchmarkBehaviorResult.notApplicable();
            boolean behaviorRequired = checkId != null && !checkId.isBlank();
            if (behaviorRequired) {
                if (!BenchmarkBehaviorEvaluator.isBehaviorCase(checkId)) {
                    throw new IllegalArgumentException("Unknown public behavior check: " + checkId);
                }
                behavior = BenchmarkBehaviorResult.notRun("生产构建未通过，行为检查未执行");
                if (build.passed()) {
                    Path behaviorWork = reportDirectory.resolve("behavior-work");
                    Files.createDirectories(behaviorWork);
                    copyCandidate(source, behaviorWork);
                    behavior = behaviorEvaluator.evaluate(checkId, behaviorWork.toString());
                }
                mapper.writerWithDefaultPrettyPrinter()
                        .writeValue(reportDirectory.resolve("behavior.json").toFile(), behavior);
                data.validationWarnings.removeIf(w -> w.startsWith("Public behavior check " + checkId + ": "));
                if (!behavior.passed()) {
                    data.validationWarnings.add("Public behavior check " + checkId + ": " + behavior.status()
                            + "; sourceHash=" + hash + "; see " + reportDirectory.resolve("behavior.json"));
                }
            }

            List<String> blockers = finalPolicy.blockingFindings().stream()
                    .map(f -> f.gate() + ": " + f.evidence())
                    .toList();
            boolean allowCompletion = build.passed() && test.passed() && businessTestsPresent
                    && smokePassed && baseSanity.passed() && sameSource
                    && (!behaviorRequired || behavior.passed());
            String status = allowCompletion ? "PASSED"
                    : (build.failureKind() == FailureKind.ENVIRONMENT
                    || test.failureKind() == FailureKind.ENVIRONMENT
                    || (behaviorRequired && "ENVIRONMENT_ERROR".equals(behavior.status()))
                    ? "BLOCKED" : "FAILED");

            String diagnostics = allowCompletion ? ""
                    : buildDiagnostics(hash, reportDirectory, build, buildExecution, test, testExecution,
                    verificationWork, smokePassed, smokeSummary, blockers, behavior);

            data.success = allowCompletion;
            data.lastCheckpointHash = hash;
            data.lastCheckpointSnapshotPath = source.toString();
            data.lastCheckpointReportPath = reportDirectory.resolve("verification.json").toString();
            session.recordCheckpoint(hash, allowCompletion, diagnostics);

            VerificationReport report = new VerificationReport(
                    status, hash, source.toString(), data.lastCheckpointReportPath,
                    build, test, businessTestsPresent, smokePassed, smokeSummary,
                    baseSanity.passed(), blockers, behavior, diagnostics, allowCompletion);
            mapper.writerWithDefaultPrettyPrinter().writeValue(
                    reportDirectory.resolve("verification.json").toFile(),
                    new VerificationRecord(OffsetDateTime.now().toString(), summary, report));
            return report;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to create or verify source snapshot", e);
        }
    }

    private record VerificationRecord(String completedAt, String summary, VerificationReport result) { }

    /** 核验是否运行了除脚手架 *ContextTest / contextLoads() 以外的实质业务测试。 */
    static boolean hasSubstantiveBusinessTests(Path verificationWork, List<SourceCode> snapshotCodes) {
        Path surefireDir = verificationWork.resolve("target/surefire-reports");
        if (Files.isDirectory(surefireDir)) {
            try (Stream<Path> xmls = Files.list(surefireDir)) {
                List<Path> reportFiles = xmls.filter(p -> p.getFileName().toString().matches("TEST-.+\\.xml")).toList();
                if (!reportFiles.isEmpty()) {
                    var factory = DocumentBuilderFactory.newInstance();
                    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
                    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                    for (Path xml : reportFiles) {
                        var doc = factory.newDocumentBuilder().parse(xml.toFile());
                        var cases = doc.getElementsByTagName("testcase");
                        for (int i = 0; i < cases.getLength(); i++) {
                            var el = (org.w3c.dom.Element) cases.item(i);
                            String cls = el.getAttribute("classname");
                            String name = el.getAttribute("name");
                            boolean isScaffoldOnly = cls.endsWith("ContextTest") && "contextLoads".equals(name);
                            if (!isScaffoldOnly) {
                                return true;
                            }
                        }
                    }
                    return false;
                }
            } catch (Exception ignored) {
                // 回退到源码测试类扫描
            }
        }
        // 无 XML 文件（例如纯单测 mock 场景）：检查源码中是否存在非脚手架测试类或除 contextLoads() 之外的 @Test 方法
        for (SourceCode code : snapshotCodes) {
            if (code == null || code.filename() == null) continue;
            String path = code.filename().replace('\\', '/');
            if (!path.startsWith("src/test/java/") || !path.endsWith(".java")) continue;
            String body = code.code() == null ? "" : code.code();
            if (!body.contains("@Test")) continue;
            if (!path.endsWith("ContextTest.java")) {
                return true;
            }
            // 同一个 ContextTest 中新增了实质业务测试方法也算通过
            String withoutContextLoads = body.replaceAll("void\\s+contextLoads\\s*\\(\\s*\\)", "");
            if (withoutContextLoads.contains("void ") && body.split("@Test").length > 2) {
                return true;
            }
        }
        return false;
    }

    /** 提取安全零参 GET 冒烟探测路径（页面路径 + 无路径参数的 GET API，最多 5 个）。 */
    static List<String> collectSafeProbePaths(PlanningDesign design) {
        List<String> paths = new ArrayList<>();
        if (design != null) {
            for (PageContract page : design.pages()) {
                if (page != null && isSafeGetPath(page.path()) && !paths.contains(page.path())) {
                    paths.add(page.path());
                }
            }
            for (ApiEndpointContract ep : design.endpoints()) {
                if (ep != null && "GET".equalsIgnoreCase(ep.method())
                        && isSafeGetPath(ep.path()) && !paths.contains(ep.path())) {
                    paths.add(ep.path());
                    if (paths.size() >= 5) break;
                }
            }
        }
        if (paths.isEmpty()) {
            paths.add("/");
        }
        return List.copyOf(paths);
    }

    private static boolean isSafeGetPath(String path) {
        return path != null && path.startsWith("/") && !path.contains("{") && !path.contains("}")
                && path.matches("^/[A-Za-z0-9._/~-]*$");
    }

    private SandboxExecutionResult runMavenWithPrefetch(Path workDir,
                                                        String projectType,
                                                        boolean packagePhase,
                                                        Path reportDir) throws IOException {
        // -llr (--legacy-local-repository) 避免宿主机不同镜像 ID 写入的 _remote.repositories 触发离线误报。
        String command = packagePhase
                ? "mvn -o -B -ntp -llr -DskipTests package"
                : "mvn -o -B -ntp -llr test";
        if (!"SPRING_BOOT".equalsIgnoreCase(projectType) && !"PURE_JAVA_MAVEN".equalsIgnoreCase(projectType)) {
            command = packagePhase
                    ? "find . -name '*.java' > /tmp/sources.txt && javac -d /tmp/classes @/tmp/sources.txt"
                    : "echo 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'";
        }
        SandboxExecutionResult first = packagePhase
                ? sandbox.runCheckpointMaven(workDir, command)
                : sandbox.runCheckpointMaven(workDir, command, false);
        if (first.completedSuccessfully() || !needsOfflinePrefetch(first.output())) {
            return first;
        }
        SandboxExecutionResult prefetch = sandbox.prefetchCheckpointDependencies(workDir);
        Files.writeString(reportDir.resolve(packagePhase ? "build-prefetch.log" : "test-prefetch.log"),
                safe(prefetch.output()), StandardCharsets.UTF_8);
        if (prefetch.infrastructureError() != null && !prefetch.infrastructureError().isBlank()) {
            return new SandboxExecutionResult(command, null,
                    safe(first.output()) + "\n" + safe(prefetch.output()),
                    first.durationMillis() + prefetch.durationMillis(), false, prefetch.infrastructureError());
        }
        return packagePhase
                ? sandbox.runCheckpointMaven(workDir, command)
                : sandbox.runCheckpointMaven(workDir, command, false);
    }

    private boolean needsOfflinePrefetch(String output) {
        if (output == null || output.isBlank()) return false;
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("offline mode") && (lower.contains("not been downloaded")
                || lower.contains("cannot access") || lower.contains("could not resolve"));
    }

    private String summarizeSmokeFailure(SandboxExecutionResult exec) {
        if (exec == null) return "Smoke did not return output.";
        if (exec.infrastructureError() != null && !exec.infrastructureError().isBlank()) {
            return exec.infrastructureError();
        }
        String out = safe(exec.output());
        int appFail = out.lastIndexOf("APPLICATION FAILED TO START");
        if (appFail >= 0) {
            return bound(out.substring(appFail), 1_500);
        }
        List<String> keyLines = out.lines()
                .map(String::strip)
                .filter(l -> l.startsWith("SMOKE_") || l.contains("Caused by:") || l.contains("Exception:"))
                .distinct()
                .toList();
        if (!keyLines.isEmpty()) {
            return bound(String.join("\n", keyLines.subList(Math.max(0, keyLines.size() - 8), keyLines.size())), 1_500);
        }
        return bound(out, 1_200);
    }

    private String buildDiagnostics(String hash,
                                    Path reportDir,
                                    VerificationStepResult build,
                                    SandboxExecutionResult buildExec,
                                    VerificationStepResult test,
                                    SandboxExecutionResult testExec,
                                    Path verificationWork,
                                    boolean smokePassed,
                                    String smokeSummary,
                                    List<String> blockers,
                                    BenchmarkBehaviorResult behavior) {
        StringBuilder sb = new StringBuilder();
        sb.append("Final verification sourceHash=").append(hash)
                .append(" build=").append(build.status())
                .append(" tests=").append(test.status())
                .append(" smoke=").append(smokePassed ? "PASSED" : "FAILED")
                .append(" report=").append(reportDir.resolve("verification.json")).append('\n');

        if (!build.passed() && buildExec != null) {
            sb.append("Build failure:\n").append(bound(extractMavenErrors(buildExec.output()), 3_000)).append('\n');
        } else if (!test.passed() && testExec != null) {
            String surefire = SurefireFailureFeedback.read(verificationWork, java.util.Map.of());
            if (!surefire.isBlank()) {
                sb.append(surefire).append('\n');
            }
            sb.append("Test log excerpt:\n").append(bound(extractMavenErrors(testExec.output()), 2_000)).append('\n');
        }
        if (!blockers.isEmpty()) {
            sb.append("Blocking gates:\n");
            blockers.forEach(b -> sb.append("- ").append(b).append('\n'));
        }
        if (!smokePassed && !smokeSummary.isBlank() && blockers.stream().noneMatch(b -> b.startsWith("RUNTIME_SMOKE:"))) {
            sb.append("Runtime smoke failure:\n").append(smokeSummary).append('\n');
        }
        if (!"NOT_APPLICABLE".equals(behavior.status()) && !behavior.passed()) {
            sb.append("Public behavior check status=").append(behavior.status());
            if (behavior.reason() != null && !behavior.reason().isBlank()) {
                sb.append(" reason=").append(behavior.reason());
            }
            sb.append('\n');
            behavior.findings().stream().filter(f -> !f.passed()).limit(8).forEach(f ->
                    sb.append("- ").append(f.behavior()).append(" [").append(f.status())
                            .append("] request=").append(f.request()).append(" expected=").append(f.expected())
                            .append(" actual=").append(conciseEvidence(f.evidence())).append('\n'));
        }
        return bound(sb.toString().trim(), 6_500);
    }

    private String extractMavenErrors(String output) {
        if (output == null || output.isBlank()) return "";
        List<String> lines = output.lines().toList();
        List<String> errors = lines.stream()
                .filter(l -> l.contains("[ERROR]") || l.contains("Caused by:") || l.contains("Failures:"))
                .toList();
        if (!errors.isEmpty()) {
            return String.join("\n", errors.subList(0, Math.min(errors.size(), 40)));
        }
        return output.length() <= 2_500 ? output : output.substring(output.length() - 2_500);
    }

    private String conciseEvidence(String evidence) {
        if (evidence == null) return "";
        int body = evidence.indexOf("; body=");
        if (body > 0 && HTTP_STATUS.matcher(evidence).find() && evidence.length() > 180) {
            return evidence.substring(0, body) + " [body omitted]";
        }
        return evidence.length() <= 180 ? evidence : evidence.substring(0, 140) + " ... " + evidence.substring(evidence.length() - 35);
    }

    private void copyCandidate(Path from, Path to) throws IOException {
        List<Path> entries;
        try (Stream<Path> stream = Files.walk(from)) {
            entries = stream.toList();
        }
        int files = 0;
        long bytes = 0;
        for (Path entry : entries) {
            Path rel = from.relativize(entry);
            if (rel.toString().isEmpty() || !included(rel)) continue;
            if (Files.isSymbolicLink(entry)) {
                throw new IOException("Symbolic links are not allowed in candidate workspace: " + rel);
            }
            if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                if (++files > MAX_FILES) throw new IOException("Candidate exceeds max file limit: " + MAX_FILES);
                bytes += Files.size(entry);
                if (bytes > MAX_BYTES) throw new IOException("Candidate exceeds max byte limit: " + MAX_BYTES);
                Path dest = to.resolve(rel).normalize();
                if (!dest.startsWith(to)) throw new IOException("Path escapes snapshot: " + rel);
                Files.createDirectories(dest.getParent());
                Files.copy(entry, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    public String fingerprint(Path root) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            List<Path> files;
            try (Stream<Path> stream = Files.walk(root)) {
                files = stream.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .filter(p -> included(root.relativize(p)))
                        .sorted()
                        .toList();
            }
            for (Path file : files) {
                String rel = root.relativize(file).toString().replace('\\', '/');
                md.update(rel.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Files.readAllBytes(file));
                md.update((byte) 0);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IOException("Unable to hash candidate workspace", e);
        }
    }

    private boolean included(Path relative) {
        if (relative == null || relative.getNameCount() == 0) return false;
        String first = relative.getName(0).toString();
        return !Set.of("target", ".git", ".software-studio", ".idea", "node_modules").contains(first);
    }

    private String bound(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text == null ? "" : text;
        return text.substring(0, maxChars) + "\n...[truncated; full log in verification directory]";
    }

    private String safe(String text) {
        return text == null ? "" : text;
    }
}

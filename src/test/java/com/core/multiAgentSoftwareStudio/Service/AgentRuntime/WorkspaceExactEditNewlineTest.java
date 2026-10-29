package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Service.Contract.ProjectProfileService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.DevelopmentMilestoneService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PlanningNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** 通过真实工具入口验证换行兼容及编辑保护，不启动容器或调用模型。 */
class WorkspaceExactEditNewlineTest {
    private static final String SOURCE = "src/main/java/demo/App.java";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final WorkspaceToolRegistry registry = new WorkspaceToolRegistry(JSON,
            mock(DockerSandboxService.class), new WorkspaceService(new SourceCodePathService()),
            mock(ProjectProfileService.class), new WorkspacePatchService(), mock(WorkspaceCheckpointService.class),
            mock(PlanningNodeService.class), new DevelopmentMilestoneService(JSON));

    @TempDir
    Path projectRoot;

    /** 原失败参数保持不变，同版本文件由完整读取正文及 SHA-256 确认。 */
    @ParameterizedTest(name = "历史第 {0} 轮")
    @MethodSource("savedFailures")
    void replaysOriginalRejectedRequests(int turn, JsonNode fixture) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        fixture.path("files").fields().forEachRemaining(entry -> files.put(entry.getKey(), entry.getValue().asText()));
        var session = prepare(files);
        for (var edit : fixture.path("arguments").path("edits")) {
            assertEquals(edit.path("expectedHash").asText(), readHash(session, edit.path("path").asText()));
        }
        var result = JSON.readTree(registry.execute("apply_edits", fixture.path("arguments").toString(), session));
        assertEquals(files.size(), result.path("applied").asInt(), "turn=" + turn + ": " + result);
        for (String path : files.keySet()) {
            assertEquals(fixture.path("expectedFiles").path(path).asText(), Files.readString(projectRoot.resolve(path)));
        }
        assertEquals(files.size(), session.writeVersion());
    }

    /** 从已提取的真实审计夹具加载六个独立请求，避免依赖本机历史日志目录。 */
    static Stream<Arguments> savedFailures() throws Exception {
        try (var input = WorkspaceExactEditNewlineTest.class.getResourceAsStream("/agent-runtime/crlf-edit-replay.json")) {
            var cases = JSON.readTree(input).path("cases");
            List<Arguments> arguments = new ArrayList<>();
            for (var fixture : cases) arguments.add(Arguments.of(fixture.path("modelTurn").asInt(), fixture));
            return arguments.stream();
        }
    }

    /** 两种平台换行均可用于定位，但写入保持原片段的换行格式。 */
    @ParameterizedTest
    @MethodSource("lineEndings")
    void matchesEitherLineEndingAndPreservesSourceFormat(String sourceEnding, String requestEnding) throws Exception {
        String original = "before" + sourceEnding + "    first;" + sourceEnding + "    second;" + sourceEnding + "after";
        var session = prepare(Map.of(SOURCE, original));
        var result = edit(session, SOURCE, "    first;" + requestEnding + "    second;",
                "    changed;" + requestEnding + "    added;" + requestEnding + "    second;");
        assertEquals(1, result.path("applied").asInt(), result.toString());
        assertEquals("before" + sourceEnding + "    changed;" + sourceEnding + "    added;" + sourceEnding
                + "    second;" + sourceEnding + "after", Files.readString(projectRoot.resolve(SOURCE)));
    }

    /** 覆盖同平台和跨平台请求，防止兼容分支改变正常编辑。 */
    static Stream<Arguments> lineEndings() {
        return Stream.of(Arguments.of("\r\n", "\n"), Arguments.of("\n", "\r\n"),
                Arguments.of("\r\n", "\r\n"), Arguments.of("\n", "\n"));
    }

    /** 单行定位后插入多行内容时，仍沿用已有文件的换行格式。 */
    @Test
    void singleLineReplacementUsesExistingFileLineEnding() throws Exception {
        var session = prepare(Map.of(SOURCE, "first\r\nsecond\r\n"));
        assertEquals(1, edit(session, SOURCE, "second", "changed\nadded").path("applied").asInt());
        assertEquals("first\r\nchanged\r\nadded\r\n", Files.readString(projectRoot.resolve(SOURCE)));
    }

    /** 只修改命中的片段，混合换行文件的其余字节保持原样。 */
    @Test
    void preservesUntouchedMixedLineEndings() throws Exception {
        var session = prepare(Map.of(SOURCE, "outside\nfirst\r\nsecond\r\ntail\n"));
        assertEquals(1, edit(session, SOURCE, "first\nsecond", "changed\nsecond").path("applied").asInt());
        assertEquals("outside\nchanged\r\nsecond\r\ntail\n", Files.readString(projectRoot.resolve(SOURCE)));
    }

    /** 换行等价后出现两处匹配时拒绝整组编辑，避免误选其中一处。 */
    @Test
    void normalizedAmbiguityDoesNotPartiallyWriteBatch() throws Exception {
        String ambiguous = "first\r\nsecond\r\nfirst\nsecond\n";
        var session = prepare(Map.of(SOURCE, ambiguous, "README.md", "before\r\nnext\r\n"));
        var result = apply(session, List.of(
                request("README.md", readHash(session, "README.md"), "before\nnext", "changed\nnext"),
                request(SOURCE, readHash(session, SOURCE), "first\nsecond", "changed")));
        assertEquals("EDIT_NOT_UNIQUE", result.path("error").asText());
        assertEquals(ambiguous, Files.readString(projectRoot.resolve(SOURCE)));
        assertEquals("before\r\nnext\r\n", Files.readString(projectRoot.resolve("README.md")));
        assertEquals(0, session.writeVersion());
    }

    /** 只放宽 CRLF/LF 等价，缩进或正文不同仍必须拒绝。 */
    @Test
    void doesNotIgnoreWhitespaceOrOverlappingMatches() throws Exception {
        String original = "    first\r\n    second\r\naaa\r\n";
        var session = prepare(Map.of(SOURCE, original));
        for (String oldText : List.of("  first\n  second", "aa", "missing\ntext")) {
            assertEquals("EDIT_NOT_UNIQUE", edit(session, SOURCE, oldText, "changed").path("error").asText());
        }
        assertEquals(original, Files.readString(projectRoot.resolve(SOURCE)));
        assertEquals(0, session.writeVersion());
    }

    /** 即使只是换行变化，原始字节哈希不匹配也不能接受旧请求。 */
    @Test
    void newlineCompatibilityDoesNotBypassHashCheck() throws Exception {
        var session = prepare(Map.of(SOURCE, "first\nsecond\n"));
        String hash = readHash(session, SOURCE);
        Files.writeString(projectRoot.resolve(SOURCE), "first\r\nsecond\r\n", StandardCharsets.UTF_8);
        var result = apply(session, List.of(request(SOURCE, hash, "first\nsecond", "changed")));
        assertEquals("STALE_FILE", result.path("error").asText());
        assertEquals("first\r\nsecond\r\n", Files.readString(projectRoot.resolve(SOURCE)));
        assertEquals(0, session.writeVersion());
    }

    /** 同组后续编辑基于已暂存正文定位，仍共享组开始时的完整哈希。 */
    @Test
    void chainedEditsUseStagedContentAndOriginalHash() throws Exception {
        var session = prepare(Map.of(SOURCE, "first\r\nsecond\r\n"));
        String hash = readHash(session, SOURCE);
        var result = apply(session, List.of(request(SOURCE, hash, "first\nsecond", "changed\nsecond"),
                request(SOURCE, hash, "changed\nsecond", "final\nsecond")));
        assertEquals(1, result.path("applied").asInt(), result.toString());
        assertEquals("final\r\nsecond\r\n", Files.readString(projectRoot.resolve(SOURCE)));
        assertEquals(1, session.writeVersion());
    }

    /** 在独立临时工作区写入测试起点，不接触生成产物。 */
    private WorkspaceAgentSession prepare(Map<String, String> files) throws Exception {
        for (var file : files.entrySet()) {
            Path path = projectRoot.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue(), StandardCharsets.UTF_8);
        }
        return new WorkspaceAgentSession(projectRoot, WorkspaceAgentMode.DEVELOPMENT,
                new SoftwareStudioWorkflowData("Exact edit newline regression"), ignored -> {}, files, Set.of());
    }

    /** 通过真实读取工具取得原始文件哈希。 */
    private String readHash(WorkspaceAgentSession session, String path) throws Exception {
        return JSON.readTree(registry.execute("read_files", JSON.writeValueAsString(Map.of("paths", List.of(path))), session))
                .at("/files/0/sha256").asText();
    }

    /** 构造单次精确编辑，便于各用例关注输入及磁盘结果。 */
    private JsonNode edit(WorkspaceAgentSession session, String path, String oldText, String newText) throws Exception {
        return apply(session, List.of(request(path, readHash(session, path), oldText, newText)));
    }

    /** 沿用正式工具参数和分发入口。 */
    private JsonNode apply(WorkspaceAgentSession session, List<Map<String, String>> edits) throws Exception {
        return JSON.readTree(registry.execute("apply_edits", JSON.writeValueAsString(Map.of("edits", edits)), session));
    }

    /** 保留原始换行作为工具请求正文，不在测试请求端修正。 */
    private Map<String, String> request(String path, String hash, String oldText, String newText) {
        return Map.of("path", path, "expectedHash", hash, "oldText", oldText, "newText", newText);
    }
}

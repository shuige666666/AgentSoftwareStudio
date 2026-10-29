package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Service.Contract.ProjectProfileService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.DevelopmentMilestoneService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PlanningNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 用真实工具入口区分参数缺失和旧版本，所有回放只在临时目录运行。 */
class WorkspaceExpectedHashTest {
    private static final String SOURCE = "src/main/java/demo/App.java";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final WorkspaceToolRegistry registry = new WorkspaceToolRegistry(JSON,
            mock(DockerSandboxService.class), new WorkspaceService(new SourceCodePathService()),
            mock(ProjectProfileService.class), new WorkspacePatchService(), mock(WorkspaceCheckpointService.class),
            mock(PlanningNodeService.class), new DevelopmentMilestoneService(JSON));

    @TempDir
    Path projectRoot;

    /** 六个缺失或空哈希不能报版本变化；真实旧哈希继续拒绝，全部拒绝均不写入。 */
    @ParameterizedTest(name = "原请求第 {0} 轮")
    @MethodSource("savedFailures")
    void replaysOriginalRejectedRequests(int turn, JsonNode fixture) throws Exception {
        var session = prepareReplay(fixture);
        Path path = projectRoot.resolve(fixture.path("path").asText());
        byte[] before = Files.readAllBytes(path);
        long writesBefore = session.writeVersion();
        var result = apply(session, fixture.path("arguments"));
        assertEquals(fixture.path("expectedError").asText(), result.path("error").asText(), "turn=" + turn);
        assertFalse(result.path("ok").asBoolean(true));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertEquals(writesBefore, session.writeVersion());
        if (turn != 33) {
            assertTrue(result.path("message").asText().contains("expectedHash"));
            assertTrue(result.path("message").asText().contains("read_files"));
            assertTrue(result.path("message").asText().contains("No files were written"));
            assertFalse(result.toString().contains(readHash(session, fixture.path("path").asText())),
                    "错误反馈不能代填当前哈希，绕过模型基于已读版本编辑的约束");
        }
    }

    /** 只补齐哈希验证恢复路径；空替换仍被拒绝，不把参数修复误记为业务正确。 */
    @ParameterizedTest(name = "仅补哈希第 {0} 轮")
    @MethodSource("missingHashFailures")
    void retriesWithOnlyHashCorrected(int turn, JsonNode fixture) throws Exception {
        var session = prepareReplay(fixture);
        String path = fixture.path("path").asText();
        String before = Files.readString(projectRoot.resolve(path), StandardCharsets.UTF_8);
        long writesBefore = session.writeVersion();
        ObjectNode arguments = fixture.path("arguments").deepCopy();
        ObjectNode edit = (ObjectNode) arguments.path("edits").get(0);
        edit.put("expectedHash", readHash(session, path));
        var result = apply(session, arguments);
        if (turn == 41) {
            assertEquals("EDIT_NOT_UNIQUE", result.path("error").asText());
            assertEquals(before, Files.readString(projectRoot.resolve(path), StandardCharsets.UTF_8));
            assertEquals(writesBefore, session.writeVersion());
        } else {
            assertEquals(1, result.path("applied").asInt(), result.toString());
            String expected = before.replace("\r\n", "\n").replace(
                    edit.path("oldText").asText().replace("\r\n", "\n"),
                    edit.path("newText").asText().replace("\r\n", "\n"));
            assertEquals(expected, Files.readString(projectRoot.resolve(path), StandardCharsets.UTF_8)
                    .replace("\r\n", "\n"));
            assertEquals(writesBefore + 1, session.writeVersion());
        }
    }

    /** null、纯空白和空文件仍属于已有文件的必填参数保护。 */
    @ParameterizedTest
    @ValueSource(strings = {"", "class App {}\n"})
    void rejectsNullAndWhitespaceHashesForExistingFiles(String original) throws Exception {
        var session = prepare(Map.of(SOURCE, original));
        for (JsonNode missing : List.of(JSON.nullNode(), JSON.getNodeFactory().textNode(" \t\n"))) {
            var edit = request(SOURCE, "", original, "class App { int value; }\n");
            edit.set("expectedHash", missing);
            assertEquals("MISSING_EXPECTED_HASH", apply(session, batch(edit)).path("error").asText());
            assertEquals(original, Files.readString(projectRoot.resolve(SOURCE), StandardCharsets.UTF_8));
            assertEquals(0, session.writeVersion());
        }
    }

    /** 后续同文件或跨文件缺失哈希时，先前暂存的合法编辑也不能落盘。 */
    @ParameterizedTest
    @ValueSource(strings = {SOURCE, "README.md"})
    void missingHashRejectsWholeBatch(String missingPath) throws Exception {
        var files = Map.of(SOURCE, "first\nsecond\n", "README.md", "notes\n");
        var session = prepare(files);
        var first = request(SOURCE, readHash(session, SOURCE), "first", "changed");
        var missing = request(missingPath, "", missingPath.equals(SOURCE) ? "changed" : "notes", "final");
        missing.remove("expectedHash");
        var result = apply(session, batch(first, missing));
        assertEquals("MISSING_EXPECTED_HASH", result.path("error").asText());
        for (var file : files.entrySet()) {
            assertArrayEquals(file.getValue().getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(projectRoot.resolve(file.getKey())));
        }
        assertEquals(0, session.writeVersion());
    }

    /** 新文件整组编辑仍使用空哈希，不能因内存暂存而误判为已有文件。 */
    @Test
    void newFileChainedEditsStillAllowEmptyHash() throws Exception {
        var session = prepare(Map.of());
        var result = apply(session, batch(request(SOURCE, "", "", "first\n"),
                request(SOURCE, "", "first", "final")));
        assertEquals(1, result.path("applied").asInt(), result.toString());
        assertEquals("final\n", Files.readString(projectRoot.resolve(SOURCE), StandardCharsets.UTF_8));
        assertEquals(1, session.writeVersion());
    }

    /** 读取可移植的历史夹具，不依赖测试机器保留生成目录。 */
    static Stream<Arguments> savedFailures() throws Exception {
        try (var input = WorkspaceExpectedHashTest.class.getResourceAsStream("/agent-runtime/expected-hash-replay.json")) {
            List<Arguments> result = new ArrayList<>();
            for (var fixture : JSON.readTree(input).path("cases")) {
                result.add(Arguments.of(fixture.path("modelTurn").asInt(), fixture));
            }
            return result.stream();
        }
    }

    /** 参数恢复不替模型更新真实旧哈希，该分支单独保留拒绝测试。 */
    static Stream<Arguments> missingHashFailures() throws Exception {
        return savedFailures().filter(arguments -> (int) arguments.get()[0] != 33);
    }

    /** 从拒绝前完整读取起步，再执行其间真实成功写入，恢复当时版本。 */
    private WorkspaceAgentSession prepareReplay(JsonNode fixture) throws Exception {
        String path = fixture.path("path").asText();
        var session = prepare(Map.of(path, fixture.path("source").asText()));
        assertEquals(fixture.path("sourceHash").asText(), readHash(session, path));
        for (var step : fixture.path("setupSteps")) {
            var result = JSON.readTree(registry.execute(step.path("toolName").asText(),
                    step.path("arguments").toString(), session));
            assertEquals(step.path("result"), result, "历史准备写入第 " + step.path("modelTurn").asInt() + " 轮");
        }
        return session;
    }

    /** 测试源码写入独立临时工作区，原始审计和产物不参与修改。 */
    private WorkspaceAgentSession prepare(Map<String, String> files) throws Exception {
        for (var file : files.entrySet()) {
            Path path = projectRoot.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue(), StandardCharsets.UTF_8);
        }
        return new WorkspaceAgentSession(projectRoot, WorkspaceAgentMode.DEVELOPMENT,
                new SoftwareStudioWorkflowData("Expected hash diagnostic regression"), ignored -> {}, files, Set.of());
    }

    /** 用正式读取工具获取已读版本的完整哈希。 */
    private String readHash(WorkspaceAgentSession session, String path) throws Exception {
        return JSON.readTree(registry.execute("read_files", JSON.writeValueAsString(Map.of("paths", List.of(path))), session))
                .at("/files/0/sha256").asText();
    }

    /** 通过分发入口执行原始请求，不在测试侧填补缺失参数。 */
    private JsonNode apply(WorkspaceAgentSession session, JsonNode arguments) throws Exception {
        return JSON.readTree(registry.execute("apply_edits", arguments.toString(), session));
    }

    /** 构造可删除字段的请求，覆盖真实模型的参数遗漏。 */
    private ObjectNode request(String path, String hash, String oldText, String newText) {
        return JSON.createObjectNode().put("path", path).put("expectedHash", hash)
                .put("oldText", oldText).put("newText", newText);
    }

    /** 将多个编辑作为同一预检及提交批次。 */
    private ObjectNode batch(ObjectNode... edits) {
        var arguments = JSON.createObjectNode();
        arguments.putArray("edits").addAll(List.of(edits));
        return arguments;
    }
}

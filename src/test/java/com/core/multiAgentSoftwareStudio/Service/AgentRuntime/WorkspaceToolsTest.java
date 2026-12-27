package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.TestSummary;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStatus;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStepResult;
import com.core.multiAgentSoftwareStudio.Service.Verification.ProjectVerificationService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkspaceToolsTest {
    @TempDir
    Path projectRoot;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void exposesExactlySevenCleanUniversalTools() {
        WorkspaceTools tools = new WorkspaceTools(mock(DockerSandboxService.class),
                mock(ProjectVerificationService.class), mapper);
        List<String> names = tools.definitions().stream().map(d -> d.name()).toList();
        assertEquals(List.of("list_files", "search_code", "read_file", "write_file", "edit_file", "bash", "finish"), names);
    }

    @Test
    void writeReadSearchListAndProtectSensitiveDirectories() throws Exception {
        Files.createDirectories(projectRoot.resolve(".software-studio"));
        Files.writeString(projectRoot.resolve(".software-studio/project-spec.md"), "# Spec\nB1: create note\n", StandardCharsets.UTF_8);
        Files.createDirectories(projectRoot.resolve("target"));
        Files.writeString(projectRoot.resolve("target/ignored.txt"), "build artifact", StandardCharsets.UTF_8);

        WorkspaceTools tools = new WorkspaceTools(mock(DockerSandboxService.class),
                mock(ProjectVerificationService.class), mapper);
        DevelopmentSession session = newSession();

        // write_file 自动创建父目录
        JsonNode writeRes = mapper.readTree(tools.execute(session, new ToolCall("1", "write_file",
                "{\"path\":\"src/main/java/demo/Note.java\",\"content\":\"package demo;\\npublic class Note {}\\n\"}")));
        assertEquals("OK", writeRes.path("status").asText());
        assertTrue(session.changedFiles().contains("src/main/java/demo/Note.java"));

        // 禁止写入 .software-studio 或路径穿越
        JsonNode forbidden = mapper.readTree(tools.execute(session, new ToolCall("2", "write_file",
                "{\"path\":\".software-studio/prd.json\",\"content\":\"hacked\"}")));
        assertEquals("INVALID_PATH", forbidden.path("error").asText());
        JsonNode escape = mapper.readTree(tools.execute(session, new ToolCall("3", "write_file",
                "{\"path\":\"../outside.txt\",\"content\":\"escape\"}")));
        assertEquals("INVALID_PATH", escape.path("error").asText());

        // list_files 排除 target/ 与 .software-studio/
        JsonNode listed = mapper.readTree(tools.execute(session, new ToolCall("4", "list_files", "{}")));
        assertEquals(1, listed.path("totalFiles").asInt());
        assertEquals("src/main/java/demo/Note.java", listed.path("files").get(0).asText());

        // read_file 带 1-based 行号，且支持只读查看 .software-studio 规划文档
        JsonNode readJava = mapper.readTree(tools.execute(session, new ToolCall("5", "read_file",
                "{\"path\":\"src/main/java/demo/Note.java\"}")));
        assertTrue(readJava.path("content").asText().contains("1| package demo;"));
        JsonNode readSpec = mapper.readTree(tools.execute(session, new ToolCall("6", "read_file",
                "{\"path\":\".software-studio/project-spec.md\"}")));
        assertTrue(readSpec.path("content").asText().contains("B1: create note"));

        // search_code 精准定位行号与 glob 过滤
        JsonNode search = mapper.readTree(tools.execute(session, new ToolCall("7", "search_code",
                "{\"query\":\"class Note\",\"glob\":\"*.java\"}")));
        assertEquals(1, search.path("matchCount").asInt());
        assertTrue(search.path("matches").get(0).asText().startsWith("src/main/java/demo/Note.java:2:"));
    }

    @Test
    void editFileSupportsCrlfEquivalenceBatchAtomicAndZeroHash() throws Exception {
        Path file = projectRoot.resolve("src/main/java/demo/App.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package demo;\r\nclass App {\r\n    int a = 1;\r\n    int b = 2;\r\n}\r\n",
                StandardCharsets.UTF_8);

        WorkspaceTools tools = new WorkspaceTools(mock(DockerSandboxService.class),
                mock(ProjectVerificationService.class), mapper);
        DevelopmentSession session = newSession();

        // 无需 expectedHash，用 LF 文本即可精准编辑 CRLF 文件并保持原 CRLF 换行
        JsonNode ok = mapper.readTree(tools.execute(session, new ToolCall("e1", "edit_file",
                "{\"path\":\"src/main/java/demo/App.java\",\"edits\":["
                        + "{\"oldText\":\"int a = 1;\",\"newText\":\"int a = 10;\"},"
                        + "{\"oldText\":\"int b = 2;\",\"newText\":\"int b = 20;\"}"
                        + "]}")));
        assertEquals("OK", ok.path("status").asText());
        assertEquals(2, ok.path("appliedEdits").asInt());
        String after = Files.readString(file, StandardCharsets.UTF_8);
        assertEquals("package demo;\r\nclass App {\r\n    int a = 10;\r\n    int b = 20;\r\n}\r\n", after);

        // 批量编辑第 2 条失败时必须整组原子回滚，文件不被部分改写
        JsonNode fail = mapper.readTree(tools.execute(session, new ToolCall("e2", "edit_file",
                "{\"path\":\"src/main/java/demo/App.java\",\"edits\":["
                        + "{\"oldText\":\"int a = 10;\",\"newText\":\"int a = 99;\"},"
                        + "{\"oldText\":\"NOT_EXISTING\",\"newText\":\"x\"}"
                        + "]}")));
        assertEquals("TEXT_NOT_FOUND", fail.path("error").asText());
        assertTrue(Files.readString(file, StandardCharsets.UTF_8).contains("int a = 10;"));
    }

    @Test
    void bashDoesNotLeakHostLogPathAndFinishMarksSessionCompletedOnlyOnPass() {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        DockerSandboxService.WorkspaceShell shell = mock(DockerSandboxService.WorkspaceShell.class);
        when(sandbox.startWorkspaceShell(any())).thenReturn(shell);
        when(sandbox.runWorkspaceCommand(eq(shell), eq("mvn -o test"), eq("/workspace"), anyLong()))
                .thenReturn(new DockerSandboxService.WorkspaceCommandResult(
                        new SandboxExecutionResult("mvn -o test", 0, "BUILD SUCCESS", 120, false, null),
                        "E:\\WindowsHost\\secret-path\\shell.log"));

        ProjectVerificationService verifier = mock(ProjectVerificationService.class);
        var okBuild = new VerificationStepResult(VerificationStage.BUILD, VerificationStatus.PASSED,
                FailureKind.NONE, "mvn", 0, 10, TestSummary.empty(), "ok");
        var okTest = new VerificationStepResult(VerificationStage.TEST, VerificationStatus.PASSED,
                FailureKind.NONE, "mvn test", 0, 10, new TestSummary(2, 0, 0, 0, true), "ok");
        when(verifier.verifyFinal(any(), any())).thenReturn(
                new ProjectVerificationService.VerificationReport("PASSED", "abc", "snap", "rep",
                        okBuild, okTest, true, true, "PASSED (/)", true, List.of(), null, "", true));

        WorkspaceTools tools = new WorkspaceTools(sandbox, verifier, mapper);
        DevelopmentSession session = newSession();

        String bashRaw = tools.execute(session, new ToolCall("b1", "bash", "{\"command\":\"mvn -o test\"}"));
        assertFalse(bashRaw.contains("E:\\WindowsHost"), "Must never leak Windows host path: " + bashRaw);
        assertFalse(bashRaw.contains("fullLogPath"), bashRaw);

        String finishRaw = tools.execute(session, new ToolCall("f1", "finish", "{\"summary\":\"all done\"}"));
        assertTrue(finishRaw.contains("\"status\":\"PASSED\""));
        assertTrue(session.completed());
    }

    @Test
    void bashCapsTimeoutAt180sAndAddsActionableHintsForGrepFilteredAndTimedOutMaven() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        DockerSandboxService.WorkspaceShell shell = mock(DockerSandboxService.WorkspaceShell.class);
        when(sandbox.startWorkspaceShell(any())).thenReturn(shell);
        when(sandbox.runWorkspaceCommand(eq(shell), eq("mvn -o test 2>&1 | grep ERROR"), eq("/workspace"), eq(120_000L)))
                .thenReturn(new DockerSandboxService.WorkspaceCommandResult(
                        new SandboxExecutionResult("mvn", 1, "[ERROR] COMPILATION ERROR :", 500, false, null),
                        "ignored.log"));
        when(sandbox.runWorkspaceCommand(eq(shell), eq("mvn -o test"), eq("/workspace"), eq(180_000L)))
                .thenReturn(new DockerSandboxService.WorkspaceCommandResult(
                        new SandboxExecutionResult("mvn", null, "", 180_000, true, null),
                        "ignored.log"));

        WorkspaceTools tools = new WorkspaceTools(sandbox, mock(ProjectVerificationService.class), mapper);
        DevelopmentSession session = newSession();

        JsonNode grepFail = mapper.readTree(tools.execute(session, new ToolCall("b2", "bash",
                "{\"command\":\"mvn -o test 2>&1 | grep ERROR\"}")));
        assertTrue(grepFail.path("hint").asText().contains("without grep"));

        JsonNode timedOut = mapper.readTree(tools.execute(session, new ToolCall("b3", "bash",
                "{\"command\":\"mvn -o test\",\"timeoutSeconds\":600}")));
        assertTrue(timedOut.path("timedOut").asBoolean());
        assertTrue(timedOut.path("hint").asText().contains("@Timeout"));
    }

    private DevelopmentSession newSession() {
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("demo");
        data.projectPath = projectRoot.toString();
        return new DevelopmentSession(projectRoot, data, m -> { });
    }
}

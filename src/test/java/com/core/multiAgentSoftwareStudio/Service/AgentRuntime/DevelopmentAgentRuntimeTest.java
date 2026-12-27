package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentAuditConfig;
import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolModelResponse;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.TestSummary;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStatus;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStepResult;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Verification.ProjectVerificationService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DevelopmentAgentRuntimeTest {
    @TempDir
    Path projectRoot;

    @Test
    void feedsBackFinishFailureAndCompletesAfterFixInSameSession() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ProjectVerificationService verifier = mock(ProjectVerificationService.class);
        var failBuild = new VerificationStepResult(VerificationStage.BUILD, VerificationStatus.FAILED,
                FailureKind.MAIN_COMPILE, "mvn", 1, 10, TestSummary.empty(), "missing semicolon");
        var okBuild = new VerificationStepResult(VerificationStage.BUILD, VerificationStatus.PASSED,
                FailureKind.NONE, "mvn", 0, 10, TestSummary.empty(), "ok");
        var okTest = new VerificationStepResult(VerificationStage.TEST, VerificationStatus.PASSED,
                FailureKind.NONE, "mvn test", 0, 10, new TestSummary(2, 0, 0, 0, true), "ok");
        when(verifier.verifyFinal(any(), any()))
                .thenReturn(new ProjectVerificationService.VerificationReport("FAILED", "h1", "s", "r",
                        failBuild, VerificationStepResult.notRun(VerificationStage.TEST), false, false, "NOT_RUN",
                        false, List.of(), null, "missing semicolon on App.java", false))
                .thenReturn(new ProjectVerificationService.VerificationReport("PASSED", "h2", "s", "r",
                        okBuild, okTest, true, true, "PASSED (/)", true, List.of(), null, "", true));

        AtomicInteger turn = new AtomicInteger();
        ToolCallingModel model = (messages, defs) -> switch (turn.incrementAndGet()) {
            case 1 -> new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                    new ToolCall("c1", "write_file", "{\"path\":\"App.java\",\"content\":\"class App {}\"}"))), "tool_calls");
            case 2 -> new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                    new ToolCall("c2", "finish", "{\"summary\":\"first attempt\"}"))), "tool_calls");
            case 3 -> {
                assertTrue(messages.get(messages.size() - 1).content().contains("missing semicolon"));
                yield new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                        new ToolCall("c3", "edit_file", "{\"path\":\"App.java\",\"oldText\":\"class App {}\",\"newText\":\"public class App {}\"}"))), "tool_calls");
            }
            default -> new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                    new ToolCall("c4", "finish", "{\"summary\":\"fixed\"}"))), "tool_calls");
        };

        DevelopmentAgentRuntime runtime = buildRuntime(model, verifier, mapper, 10, 20);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("demo");
        data.projectPath = projectRoot.toString();

        WorkspaceAgentRunResult result = runtime.run(data, "# Spec", m -> { });

        assertTrue(result.completed());
        assertEquals(WorkspaceAgentStopReason.COMPLETED, result.stopReason());
        assertEquals(4, result.modelTurns());
        assertEquals("public class App {}", Files.readString(projectRoot.resolve("App.java")));
    }

    @Test
    void triggersVerificationOnPlainTextStopAndStopsOnReadOnlyStagnation() throws Exception {
        Files.writeString(projectRoot.resolve("pom.xml"), "<project/>");
        ObjectMapper mapper = new ObjectMapper();
        ProjectVerificationService verifier = mock(ProjectVerificationService.class);
        var failBuild = new VerificationStepResult(VerificationStage.BUILD, VerificationStatus.FAILED,
                FailureKind.MAIN_COMPILE, "mvn", 1, 10, TestSummary.empty(), "still failing");
        when(verifier.verifyFinal(any(), any())).thenReturn(
                new ProjectVerificationService.VerificationReport("FAILED", "h1", "s", "r",
                        failBuild, VerificationStepResult.notRun(VerificationStage.TEST), false, false, "NOT_RUN",
                        false, List.of(), null, "still failing", false));

        AtomicInteger turn = new AtomicInteger();
        ToolCallingModel model = (messages, defs) -> {
            int t = turn.incrementAndGet();
            if (t == 1) {
                // 纯文本收尾 -> 自动验证失败并反馈诊断
                return new ToolModelResponse(ToolChatMessage.assistant("All done!", List.of()), "stop");
            }
            // 后续不断只读空转 -> 触发停滞提醒并在二次触发后退出
            return new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                    new ToolCall("r" + t, "read_file", "{\"path\":\"pom.xml\"}"))), "tool_calls");
        };

        WorkspaceAgentLimitsConfig limits = new WorkspaceAgentLimitsConfig();
        limits.getDevelopment().setMaxModelTurns(20);
        limits.getDevelopment().setMaxToolCalls(40);
        limits.getStagnation().setMaxIdenticalToolCalls(3);
        limits.getStagnation().setMaxConsecutiveReadOnlyTurns(4);
        DevelopmentAgentRuntime runtime = buildRuntime(model, verifier, mapper, limits);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("demo");
        data.projectPath = projectRoot.toString();

        WorkspaceAgentRunResult result = runtime.run(data, "# Spec", m -> { });

        assertFalse(result.completed());
        assertEquals(WorkspaceAgentStopReason.STAGNATED, result.stopReason());
        assertTrue(result.modelTurns() < 12, "Should stop early on stagnation, turns=" + result.modelTurns());
    }

    @Test
    void treatsInspectionOnlyBashAsReadOnlyButAllowsMavenAndMutatingBash() {
        ObjectMapper mapper = new ObjectMapper();
        WorkspaceTools tools = new WorkspaceTools(
                mock(DockerSandboxService.class),
                mock(ProjectVerificationService.class),
                mapper);

        assertTrue(tools.isInspectionOnlyCall(
                new ToolCall("c1", "bash", "{\"command\":\"ls /usr/share/maven/ref/repository\"}"),
                "{\"exitCode\":0,\"output\":\"ok\"}"));
        assertFalse(tools.isInspectionOnlyCall(
                new ToolCall("c2", "bash", "{\"command\":\"cd /workspace\\nmvn -o -B -ntp -llr test\"}"),
                "{\"exitCode\":0,\"output\":\"BUILD SUCCESS\"}"));
        assertFalse(tools.isInspectionOnlyCall(
                new ToolCall("c3", "bash", "{\"command\":\"echo hi > a.txt\"}"),
                "{\"exitCode\":0,\"changedFiles\":[\"a.txt\"]}"));
    }

    private DevelopmentAgentRuntime buildRuntime(ToolCallingModel model,
                                                 ProjectVerificationService verifier,
                                                 ObjectMapper mapper,
                                                 int maxTurns, int maxTools) {
        WorkspaceAgentLimitsConfig limits = new WorkspaceAgentLimitsConfig();
        limits.getDevelopment().setMaxModelTurns(maxTurns);
        limits.getDevelopment().setMaxToolCalls(maxTools);
        return buildRuntime(model, verifier, mapper, limits);
    }

    private DevelopmentAgentRuntime buildRuntime(ToolCallingModel model,
                                                 ProjectVerificationService verifier,
                                                 ObjectMapper mapper,
                                                 WorkspaceAgentLimitsConfig limits) {
        WorkspaceAgentAuditConfig auditConfig = new WorkspaceAgentAuditConfig();
        auditConfig.setEnabled(false);
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        WorkspaceTools tools = new WorkspaceTools(sandbox, verifier, mapper);
        return new DevelopmentAgentRuntime(
                model, tools, sandbox,
                new WorkspaceService(new SourceCodePathService()),
                new LlmUsageMetricsService(),
                limits,
                new ToolCallAuditService(mapper, auditConfig));
    }
}

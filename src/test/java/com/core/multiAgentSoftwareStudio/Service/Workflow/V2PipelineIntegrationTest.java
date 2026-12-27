package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Agent.JsonPromptExecutor;
import com.core.multiAgentSoftwareStudio.Agent.PlanningAgent;
import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentAuditConfig;
import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolModelResponse;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.DevelopmentAgentRuntime;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.ToolCallAuditService;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.ToolCallingModel;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceTools;
import com.core.multiAgentSoftwareStudio.Service.Generation.BatchGenerationService;
import com.core.multiAgentSoftwareStudio.Service.Generation.ProjectScaffoldService;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Verification.BasicSanityChecker;
import com.core.multiAgentSoftwareStudio.Service.Verification.ProjectVerificationService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PersistenceNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PlanningNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.PlanningArtifactPersistenceService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2 端到端离线集成测试：串联真实 PlanningAgent -> Scaffold -> DevelopmentAgentRuntime(7工具) -> ProjectVerificationService(三门禁)。
 */
class V2PipelineIntegrationTest {
    @TempDir Path tempWorkspaceParent;

    @Test
    void executesCompleteV2LinearPipelineFromPlanningToThreeGateVerification() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        LlmUsageMetricsService metrics = new LlmUsageMetricsService();

        // 1. Mock 规划模型返回精简 V2 需求与设计
        ChatLanguageModel plannerModel = mock(ChatLanguageModel.class);
        when(plannerModel.generate(anyList()))
                .thenReturn(Response.from(AiMessage.from("""
                        {
                          "projectName": "NotesV2Demo",
                          "projectGoal": "Simple notes app",
                          "userStories": ["B1: Create and list notes"],
                          "techStack": ["Java 17", "Spring Boot 3.2.4", "H2"]
                        }
                        """)))
                .thenReturn(Response.from(AiMessage.from("""
                        {
                          "projectType": "SPRING_BOOT",
                          "rootPackage": "com.example.notes",
                          "mainClassName": "com.example.notes.NotesApplication",
                          "dependencies": ["web", "validation", "jpa", "h2"],
                          "domainDesign": "Note entity stored in H2",
                          "endpoints": [
                            {"method": "POST", "path": "/api/notes", "description": "Create note"},
                            {"method": "GET", "path": "/api/notes", "description": "List notes"}
                          ],
                          "pages": [{"path": "/", "type": "STATIC_HTML", "description": "Notes UI"}],
                          "behaviorCoverage": {"B1": ["POST /api/notes", "GET /api/notes", "GET /"]}
                        }
                        """)));

        // 2. Mock Docker 沙箱（脚手架编译 + 门禁1打包 + 门禁2测试 + 门禁3容器内启动冒烟）
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("compile", 0, "BUILD SUCCESS", 10, false, null));
        when(sandbox.runCheckpointMaven(any(), eq("mvn -o -B -ntp -llr -DskipTests package")))
                .thenReturn(new SandboxExecutionResult("package", 0, "BUILD SUCCESS", 20, false, null));
        when(sandbox.runCheckpointMaven(any(), eq("mvn -o -B -ntp -llr test"), eq(false)))
                .thenReturn(new SandboxExecutionResult("test", 0,
                        "Tests run: 3, Failures: 0, Errors: 0, Skipped: 0\nBUILD SUCCESS", 20, false, null));
        when(sandbox.runSpringBootSmoke(any(), eq(List.of("/", "/api/notes"))))
                .thenReturn(new SandboxExecutionResult("smoke", 0,
                        "SMOKE_READY\nSMOKE_HTTP GET / -> 200\nSMOKE_HTTP GET /api/notes -> 200", 30, false, null));

        // 3. Mock 开发模型使用 V2 7 通用工具编写后端、前端封装代码、业务测试和 README，然后调用 finish
        AtomicInteger turn = new AtomicInteger();
        ToolCallingModel coderModel = (messages, defs) -> {
            assertEquals(7, defs.size());
            return switch (turn.incrementAndGet()) {
                case 1 -> new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                        new ToolCall("t1", "write_file",
                                "{\"path\":\"src/main/java/com/example/notes/NoteController.java\",\"content\":\"package com.example.notes;\\npublic class NoteController {}\\n\"}"),
                        new ToolCall("t2", "write_file",
                                "{\"path\":\"src/main/resources/static/index.html\",\"content\":\"<html><body><script src=\\\"app.js\\\"></script></body></html>\"}"),
                        new ToolCall("t3", "write_file",
                                "{\"path\":\"src/main/resources/static/app.js\",\"content\":\"const api=(m,p)=>fetch(p,{method:m});api('POST','/api/notes');\"}"),
                        new ToolCall("t4", "write_file",
                                "{\"path\":\"src/test/java/com/example/notes/NoteControllerTest.java\",\"content\":\"package com.example.notes;\\nimport org.junit.jupiter.api.Test;\\nclass NoteControllerTest { @Test void createsNote() {} }\\n\"}"),
                        new ToolCall("t5", "write_file",
                                "{\"path\":\"README.md\",\"content\":\"# Notes\\nRun: mvn spring-boot:run\\nTest: mvn test\\n\"}"))), "tool_calls");
                default -> new ToolModelResponse(ToolChatMessage.assistant("", List.of(
                        new ToolCall("t6", "finish", "{\"summary\":\"Implemented Notes API, UI, tests and README.\"}"))), "tool_calls");
            };
        };

        WorkspaceService workspaceService = new WorkspaceService(new SourceCodePathService()) {
            @Override
            public Path initializeProjectWorkspace(String projectName, java.util.function.Consumer<String> logger) {
                Path dir = tempWorkspaceParent.resolve("notes-v2-project");
                try {
                    Files.createDirectories(dir);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return dir;
            }
        };

        PlanningAgent planningAgent = new PlanningAgent(plannerModel, new JsonPromptExecutor(metrics), mapper);
        PlanningNodeService planningNode = new PlanningNodeService(planningAgent);
        ProjectScaffoldService scaffoldService = new ProjectScaffoldService(workspaceService, sandbox);
        RunStateService runStateService = new RunStateService(mapper);
        DevelopmentResumeService resumeService = new DevelopmentResumeService(mapper, runStateService, workspaceService);
        RunJournalService journalService = new RunJournalService();
        ProjectVerificationService verificationService = new ProjectVerificationService(
                sandbox, new VerificationResultService(), new BasicSanityChecker(),
                workspaceService, journalService, mapper);
        WorkspaceTools tools = new WorkspaceTools(sandbox, verificationService, mapper);
        WorkspaceAgentAuditConfig auditConfig = new WorkspaceAgentAuditConfig();
        auditConfig.setEnabled(false);
        DevelopmentAgentRuntime runtime = new DevelopmentAgentRuntime(
                coderModel, tools, sandbox, workspaceService, metrics,
                new WorkspaceAgentLimitsConfig(), new ToolCallAuditService(mapper, auditConfig));
        BatchGenerationService generationService = new BatchGenerationService(runtime);
        PlanningArtifactPersistenceService artifactPersistence = new PlanningArtifactPersistenceService(mapper);
        PersistenceNodeService persistenceNode = new PersistenceNodeService(workspaceService, artifactPersistence);

        SoftwareStudioWorkflowService workflow = new SoftwareStudioWorkflowService(
                planningNode, scaffoldService, runStateService, resumeService,
                generationService, persistenceNode, verificationService, metrics, journalService);

        var result = workflow.generateProjectWithResult("实现一个简易便签应用，支持 POST /api/notes 和 GET /api/notes", m -> { });

        assertTrue(result.platformSuccess());
        assertTrue(result.qualityPolicyResult().passed());
        Path projectDir = Path.of(result.projectPath());
        assertTrue(Files.exists(projectDir.resolve("pom.xml")));
        assertTrue(Files.readString(projectDir.resolve("pom.xml")).contains("spring-boot-starter-data-jpa"));
        assertTrue(Files.exists(projectDir.resolve(".software-studio/design.json")));
        assertTrue(Files.exists(projectDir.resolve(".software-studio/project-spec.md")));
        assertTrue(Files.exists(projectDir.resolve(".software-studio/run-state.json")));
        assertTrue(Files.exists(projectDir.resolve(".software-studio/delivery-report.md")));
    }
}

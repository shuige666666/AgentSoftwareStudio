package com.core.multiAgentSoftwareStudio.Service.Verification;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.DevelopmentSession;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.RunJournalService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workflow.VerificationResultService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectVerificationServiceTest {
    @TempDir Path root;

    @BeforeEach
    void setupProject() throws Exception {
        Files.writeString(root.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("README.md"), "# Demo\nRun: `mvn spring-boot:run`\nTest: `mvn test`\n",
                StandardCharsets.UTF_8);
        Path mainApp = root.resolve("src/main/java/com/example/demo/DemoApplication.java");
        Files.createDirectories(mainApp.getParent());
        Files.writeString(mainApp, "package com.example.demo;\npublic class DemoApplication {}\n", StandardCharsets.UTF_8);
        Path ctxTest = root.resolve("src/test/java/com/example/demo/DemoApplicationContextTest.java");
        Files.createDirectories(ctxTest.getParent());
        Files.writeString(ctxTest, "package com.example.demo;\nimport org.junit.jupiter.api.Test;\nclass DemoApplicationContextTest { @Test void contextLoads() {} }\n",
                StandardCharsets.UTF_8);
    }

    @Test
    void passesWhenBuildBusinessTestsSmokeAndSanityAllPass() throws Exception {
        Path bizTest = root.resolve("src/test/java/com/example/demo/NoteControllerTest.java");
        Files.writeString(bizTest, "package com.example.demo;\nimport org.junit.jupiter.api.Test;\nclass NoteControllerTest { @Test void createsNote() {} }\n",
                StandardCharsets.UTF_8);

        DockerSandboxService sandbox = mockPassingSandbox(true);
        ProjectVerificationService service = newService(sandbox);
        SoftwareStudioWorkflowData data = newData();
        DevelopmentSession session = new DevelopmentSession(root, data, m -> { });

        var report = service.verifyFinal(session, "all complete");

        assertTrue(report.allowCompletion());
        assertEquals("PASSED", report.status());
        assertTrue(report.businessTestsPresent());
        assertTrue(report.smokePassed());
        assertTrue(data.success);
        assertTrue(data.qualityPolicyResult.passed());
    }

    @Test
    void blocksWhenOnlyScaffoldContextLoadsTestExists() {
        DockerSandboxService sandbox = mockPassingSandbox(true);
        ProjectVerificationService service = newService(sandbox);
        SoftwareStudioWorkflowData data = newData();
        DevelopmentSession session = new DevelopmentSession(root, data, m -> { });

        var report = service.verifyFinal(session, "only scaffold test");

        assertFalse(report.allowCompletion());
        assertFalse(report.businessTestsPresent());
        assertTrue(report.blockers().stream().anyMatch(b -> b.startsWith("BUSINESS_TESTS_REQUIRED:")));
    }

    @Test
    void blocksAndReportsStartupErrorWhenSpringBootSmokeFails() throws Exception {
        Path bizTest = root.resolve("src/test/java/com/example/demo/NoteControllerTest.java");
        Files.writeString(bizTest, "package com.example.demo;\nimport org.junit.jupiter.api.Test;\nclass NoteControllerTest { @Test void createsNote() {} }\n",
                StandardCharsets.UTF_8);

        DockerSandboxService sandbox = mockPassingSandbox(false);
        ProjectVerificationService service = newService(sandbox);
        SoftwareStudioWorkflowData data = newData();
        DevelopmentSession session = new DevelopmentSession(root, data, m -> { });

        var report = service.verifyFinal(session, "broken startup");

        assertFalse(report.allowCompletion());
        assertFalse(report.smokePassed());
        assertTrue(report.blockers().stream().anyMatch(b -> b.startsWith("RUNTIME_SMOKE:")));
        assertTrue(report.failureDiagnostics().contains("APPLICATION FAILED TO START"));
    }

    @Test
    void collectsOnlySafeZeroArgGetProbePaths() {
        PlanningDesign design = new PlanningDesign("SPRING_BOOT", "com.example.demo",
                "com.example.demo.DemoApplication", List.of("web"), "domain",
                List.of(
                        new ApiEndpointContract("GET", "/api/notes", "", "", "", "list"),
                        new ApiEndpointContract("GET", "/api/notes/{id}", "", "", "", "by id"),
                        new ApiEndpointContract("POST", "/api/notes", "", "", "", "create"),
                        new ApiEndpointContract("GET", "/api/health", "", "", "", "health")),
                List.of(new PageContract("/", "STATIC_HTML", "UI")),
                Map.of());

        List<String> paths = ProjectVerificationService.collectSafeProbePaths(design);

        assertEquals(List.of("/", "/api/notes", "/api/health"), paths);
    }

    private DockerSandboxService mockPassingSandbox(boolean smokePasses) {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCheckpointMaven(any(), eq("mvn -o -B -ntp -llr -DskipTests package")))
                .thenReturn(new SandboxExecutionResult("package", 0, "BUILD SUCCESS", 100, false, null));
        when(sandbox.runCheckpointMaven(any(), eq("mvn -o -B -ntp -llr test"), eq(false)))
                .thenReturn(new SandboxExecutionResult("test", 0,
                        "Tests run: 2, Failures: 0, Errors: 0, Skipped: 0\nBUILD SUCCESS", 100, false, null));
        when(sandbox.runSpringBootSmoke(any(), any())).thenReturn(smokePasses
                ? new SandboxExecutionResult("smoke", 0, "SMOKE_READY\nSMOKE_HTTP GET / -> 200", 200, false, null)
                : new SandboxExecutionResult("smoke", 4,
                "SMOKE_ERROR: exited\nAPPLICATION FAILED TO START\nDescription: Bean NoteRepo not found", 200, false, null));
        return sandbox;
    }

    private ProjectVerificationService newService(DockerSandboxService sandbox) {
        return new ProjectVerificationService(
                sandbox, new VerificationResultService(), new BasicSanityChecker(),
                new WorkspaceService(new SourceCodePathService()), new RunJournalService(), new ObjectMapper());
    }

    private SoftwareStudioWorkflowData newData() {
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("demo");
        data.projectPath = root.toString();
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.demo",
                "com.example.demo.DemoApplication", List.of("web"), "domain",
                List.of(new ApiEndpointContract("GET", "/api/notes", "", "", "", "list")),
                List.of(), Map.of());
        return data;
    }
}

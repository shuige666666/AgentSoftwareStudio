package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProjectScaffoldServiceTest {
    @TempDir Path project;

    @Test
    void createsVersionedSpringBootScaffoldBeforeBusinessFiles() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectScaffoldService service = new ProjectScaffoldService(
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("投票");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("投票", "创建和计票", List.of("B1: 创建投票"), List.of("Spring Boot"));
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.polls",
                "com.example.polls.PollsApplication", List.of("web", "validation"),
                "In-memory polls", List.of(), List.of(), Map.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<version>3.2.4</version>"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-validation</artifactId>"));
        assertTrue(!pom.contains("\r\n"), "Generated pom.xml must use LF line endings");
        assertTrue(Files.readString(project.resolve("src/main/java/com/example/polls/PollsApplication.java"))
                .contains("@SpringBootApplication"));
        assertTrue(Files.exists(project.resolve("src/test/java/com/example/polls/PollsApplicationContextTest.java")));
        assertEquals(5, data.codes.size());
        assertTrue(data.scaffoldBuild.completedSuccessfully());
        verify(sandbox).runCompileInSandboxWithResult(any(), eq("SPRING_BOOT"));
        assertThrows(IllegalStateException.class, () -> service.bootstrap(data, message -> { }));
    }

    @Test
    void addsJpaH2AndThymeleafDependenciesFromV2PlanningDesign() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectScaffoldService service = new ProjectScaffoldService(
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("简易便签");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("便签", "管理便签", List.of("B1: 创建便签"), List.of("Spring Boot"));
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.notes",
                "com.example.notes.NotesApplication", List.of("web", "validation", "jpa", "h2"),
                "Notes entity in H2", List.of(),
                List.of(new PageContract("/", "THYMELEAF", "Home page")), Map.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-data-jpa</artifactId>"));
        assertTrue(pom.contains("<artifactId>h2</artifactId>"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-thymeleaf</artifactId>"));
        assertTrue(isWellFormedXml(pom));
        assertTrue(data.scaffoldSpec.baseDependencies().containsAll(List.of(
                "spring-boot-starter-data-jpa", "h2", "spring-boot-starter-thymeleaf")));
    }

    @Test
    void addsWebSocketDependencyWhenPlanned() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectScaffoldService service = new ProjectScaffoldService(
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("实时贪吃蛇");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("贪吃蛇", "实时游戏", List.of("B1: 推送状态"), List.of("Spring Boot"));
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.snake",
                "com.example.snake.SnakeApplication", List.of("web", "websocket"),
                "WebSocket game", List.of(), List.of(), Map.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-websocket</artifactId>"));
        assertTrue(isWellFormedXml(pom));
    }

    @Test
    void addsSecurityAndSecurityTestDependenciesWhenPlanned() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests test-compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectScaffoldService service = new ProjectScaffoldService(
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("协作看板");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("协作看板", "权限与任务管理", List.of("B1: 登录鉴权"), List.of("Spring Boot"));
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.kanban",
                "com.example.kanban.KanbanApplication", List.of("web", "jpa", "h2", "security"),
                "Session auth", List.of(), List.of(), Map.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-security</artifactId>"));
        assertTrue(pom.contains("<artifactId>spring-security-test</artifactId>"));
        assertTrue(isWellFormedXml(pom));
    }

    private boolean isWellFormedXml(String xml) {
        try {
            javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}

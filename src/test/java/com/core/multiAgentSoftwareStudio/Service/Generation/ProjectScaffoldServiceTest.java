package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectProfile;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectStructure;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Contract.ProjectProfileService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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

    /**
     * 业务编辑前应落下可编译的固定文件并执行真实编译入口。
     */
    @Test
    void createsVersionedSpringBootScaffoldBeforeBusinessFiles() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectProfileService profiles = mock(ProjectProfileService.class);
        when(profiles.resolve(any())).thenReturn(ProjectProfile.java17SpringBoot());
        ProjectScaffoldService service = new ProjectScaffoldService(profiles,
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("投票");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("投票", "创建和计票", List.of("B1: 创建投票"), List.of("Spring Boot"));
        data.structure = new ProjectStructure("com.example.polls", "SPRING_BOOT",
                "com.example.polls.PollsApplication", List.of());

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
    void addsJpaH2AndThymeleafDependenciesFromPlanningDesign() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectProfileService profiles = mock(ProjectProfileService.class);
        when(profiles.resolve(any())).thenReturn(ProjectProfile.java17SpringBoot());
        ProjectScaffoldService service = new ProjectScaffoldService(profiles,
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("简易便签");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("便签", "管理便签", List.of("B1: 创建便签"), List.of("Spring Boot", "H2"));
        data.structure = new ProjectStructure("com.example.notes", "SPRING_BOOT",
                "com.example.notes.NotesApplication", List.of(
                        new com.core.multiAgentSoftwareStudio.Model.Generation.FileBlueprint(
                                "NoteRepository.java", "src/main/java/com/example/notes/repository/NoteRepository.java",
                                "service", "notes", "JPA repository", List.of(), List.of()),
                        new com.core.multiAgentSoftwareStudio.Model.Generation.FileBlueprint(
                                "index.html", "src/main/resources/templates/index.html",
                                "frontend", "notes", "首页", List.of(), List.of())));
        data.contract = new com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ProjectContract(
                List.of(),
                List.of(new com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ViewContract(
                        "index", "src/main/resources/templates/index.html", "PageController", "首页")),
                List.of(), List.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-data-jpa</artifactId>"));
        assertTrue(pom.contains("<artifactId>h2</artifactId>"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-thymeleaf</artifactId>"));
        assertTrue(!pom.contains("\r\n"));
        assertTrue(isWellFormedXml(pom));
        assertTrue(data.scaffoldSpec.baseDependencies().containsAll(List.of(
                "spring-boot-starter-data-jpa", "h2", "spring-boot-starter-thymeleaf")));
    }

    @Test
    void addsWebSocketDependencyWhenRequested() throws Exception {
        DockerSandboxService sandbox = mock(DockerSandboxService.class);
        when(sandbox.runCompileInSandboxWithResult(any(), eq("SPRING_BOOT")))
                .thenReturn(new SandboxExecutionResult("mvn -DskipTests compile", 0, "BUILD SUCCESS", 100, false, null));
        ProjectProfileService profiles = mock(ProjectProfileService.class);
        when(profiles.resolve(any())).thenReturn(ProjectProfile.java17SpringBoot());
        ProjectScaffoldService service = new ProjectScaffoldService(profiles,
                new WorkspaceService(new SourceCodePathService()), sandbox);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("生成一个使用 WebSocket 推送状态的贪吃蛇游戏");
        data.projectPath = project.toString();
        data.prd = new PrdDocument("贪吃蛇", "实时游戏", List.of("B1: 推送状态"), List.of("Spring Boot", "WebSocket"));
        data.structure = new ProjectStructure("com.example.snake", "SPRING_BOOT",
                "com.example.snake.SnakeApplication", List.of());

        service.bootstrap(data, message -> { });

        String pom = Files.readString(project.resolve("pom.xml"));
        assertTrue(pom.contains("<artifactId>spring-boot-starter-websocket</artifactId>"));
        assertTrue(isWellFormedXml(pom));
        assertTrue(data.scaffoldSpec.baseDependencies().contains("spring-boot-starter-websocket"));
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

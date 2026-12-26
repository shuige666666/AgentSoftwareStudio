package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectProfile;
import com.core.multiAgentSoftwareStudio.Service.Contract.ProjectProfileService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DevelopmentResumeServiceTest {
    @TempDir Path root;

    @Test
    void loadsDesignRunStateAndDiskSourcesWithoutMilestones() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RunStateService runStateService = new RunStateService(mapper);
        Path metadata = root.resolve(".software-studio");
        Files.createDirectories(metadata);
        Files.writeString(metadata.resolve("user-request.md"), "# User Request\n\nBuild a demo\n");
        var prd = new PrdDocument("demo", "demo", List.of("B1: create"), List.of("Spring Boot"));
        var design = new PlanningDesign("SPRING_BOOT", "demo", "demo.App",
                List.of("web"), "Demo domain", List.of(), List.of(), Map.of("B1", List.of("GET /")));
        mapper.writeValue(metadata.resolve("prd.json").toFile(), prd);
        mapper.writeValue(metadata.resolve("design.json").toFile(), design);
        Files.writeString(metadata.resolve("behavior-check.json"), "{\"checkId\":\"poll-system-behavior-v1\"}");

        SoftwareStudioWorkflowData saved = new SoftwareStudioWorkflowData("Build a demo");
        saved.projectPath = root.toString();
        saved.developmentModelTurnsUsed = 12;
        saved.developmentToolCallsUsed = 23;
        saved.lastCheckpointHash = "abc123";
        saved.lastVerificationFailure = "Surefire failed: PollTest";
        runStateService.save(saved);

        Path code = root.resolve("src/main/java/demo/App.java");
        Files.createDirectories(code.getParent());
        Files.writeString(code, "package demo; class App {}", StandardCharsets.UTF_8);

        ProjectProfileService profiles = mock(ProjectProfileService.class);
        when(profiles.resolve(any())).thenReturn(ProjectProfile.java17SpringBoot());
        var service = new DevelopmentResumeService(mapper, runStateService, profiles,
                new WorkspaceService(new SourceCodePathService()));

        var resumed = service.loadResolved(root);

        assertEquals("Build a demo", resumed.userRequest);
        assertEquals(12, resumed.developmentModelTurnsUsed);
        assertEquals(23, resumed.developmentToolCallsUsed);
        assertEquals("abc123", resumed.lastCheckpointHash);
        assertEquals("Surefire failed: PollTest", resumed.lastVerificationFailure);
        assertEquals("poll-system-behavior-v1", resumed.behaviorCheckId);
        assertEquals("demo", resumed.planningDesign.rootPackage());
        assertTrue(resumed.codes.stream().anyMatch(source -> source.filename().endsWith("App.java")));
        assertThrows(IllegalArgumentException.class, () -> service.load("../outside"));
    }
}

package com.core.multiAgentSoftwareStudio.Service.Workspace;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowRunSummary;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.core.multiAgentSoftwareStudio.Service.Workspace.PlanningArtifactPersistenceService.PlanningStage.DESIGN;
import static com.core.multiAgentSoftwareStudio.Service.Workspace.PlanningArtifactPersistenceService.PlanningStage.REQUIREMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanningArtifactPersistenceServiceTest {
    @TempDir Path projectRoot;

    @Test
    void requirementStageOnlyPersistsRequestAndPrd() {
        PlanningArtifactPersistenceService service = new PlanningArtifactPersistenceService(new ObjectMapper());
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("生成一个项目");
        data.projectPath = projectRoot.toString();
        data.prd = new PrdDocument("项目", "目标", List.of(), List.of());

        service.persistStage(data, REQUIREMENT, message -> { });

        Path metadata = projectRoot.resolve(PlanningArtifactPersistenceService.METADATA_DIRECTORY);
        assertTrue(Files.exists(metadata.resolve("prd.json")));
        assertFalse(Files.exists(metadata.resolve("design.json")));
        assertFalse(Files.exists(metadata.resolve("project-spec.md")));
    }

    @Test
    void designAndSummaryStagesPersistV2ArtifactsAndDeliveryReport() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        PlanningArtifactPersistenceService service = new PlanningArtifactPersistenceService(objectMapper);
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("生成一个短链接服务");
        data.projectPath = projectRoot.toString();
        data.prd = new PrdDocument("短链接服务", "生成并访问短链接", List.of("B1: 创建短链接"), List.of("Spring Boot"));
        data.planningDesign = new PlanningDesign("SPRING_BOOT", "com.example.shorturl",
                "com.example.shorturl.ShortUrlApplication", List.of("web"),
                "Short link store", List.of(), List.of(), Map.of());

        service.persistStage(data, DESIGN, message -> { });
        service.persistRunSummary(data, WorkflowRunSummary.empty(), message -> { });

        Path metadata = projectRoot.resolve(PlanningArtifactPersistenceService.METADATA_DIRECTORY);
        assertTrue(Files.readString(metadata.resolve("user-request.md"), StandardCharsets.UTF_8)
                .contains("生成一个短链接服务"));
        assertEquals("短链接服务", objectMapper.readTree(metadata.resolve("prd.json").toFile())
                .path("projectName").asText());
        assertTrue(Files.exists(metadata.resolve("design.json")));
        assertTrue(Files.exists(metadata.resolve("project-spec.md")));
        assertTrue(Files.exists(metadata.resolve("run-summary.json")));
        assertTrue(Files.exists(metadata.resolve("delivery-report.md")));
        JsonNode manifest = objectMapper.readTree(metadata.resolve("manifest.json").toFile());
        assertTrue(manifest.path("artifacts").toString().contains("design.json"));
    }

    @Test
    void metadataDirectoryIsNotReloadedAsGeneratedSource() throws Exception {
        Path source = projectRoot.resolve("src/main/java/demo/App.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package demo; class App {}", StandardCharsets.UTF_8);
        Path metadata = projectRoot.resolve(PlanningArtifactPersistenceService.METADATA_DIRECTORY);
        Files.createDirectories(metadata);
        Files.writeString(metadata.resolve("design.json"), "{\"internal\":true}", StandardCharsets.UTF_8);

        WorkspaceService workspaceService = new WorkspaceService(new SourceCodePathService());
        var loaded = workspaceService.loadProjectFromDisk(projectRoot, message -> { });

        assertEquals(1, loaded.size());
        assertFalse(loaded.stream().anyMatch(code -> code.filename().contains(".software-studio")));
    }
}

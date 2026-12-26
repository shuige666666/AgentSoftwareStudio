package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Workflow.RunState;
import com.core.multiAgentSoftwareStudio.Service.Contract.ProjectProfileService;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * V2 轻量磁盘续接服务：读取 .software-studio/{user-request.md, prd.json, design.json, run-state.json}
 * 以及磁盘上的最新源码，不依赖里程碑状态机或历史对话重放。
 */
@Service
public class DevelopmentResumeService {
    private final ObjectMapper mapper;
    private final RunStateService runStateService;
    private final ProjectProfileService profiles;
    private final WorkspaceService workspace;

    public DevelopmentResumeService(ObjectMapper mapper,
                                    RunStateService runStateService,
                                    ProjectProfileService profiles,
                                    WorkspaceService workspace) {
        this.mapper = mapper;
        this.runStateService = runStateService;
        this.profiles = profiles;
        this.workspace = workspace;
    }

    public SoftwareStudioWorkflowData load(String projectId) {
        if (projectId == null || !projectId.matches("[\\p{L}\\p{N}_-]{1,120}")) {
            throw new IllegalArgumentException("Invalid generated project ID");
        }
        try {
            Path base = Path.of("ai_generated_projects").toAbsolutePath().normalize().toRealPath();
            Path candidate = base.resolve(projectId).normalize();
            if (!candidate.getParent().equals(base) || Files.isSymbolicLink(candidate)
                    || !Files.isDirectory(candidate)) {
                throw new IllegalArgumentException("Generated project does not exist");
            }
            Path root = candidate.toRealPath();
            if (!root.getParent().equals(base)) {
                throw new IllegalArgumentException("Generated project path escapes workspace");
            }
            return loadResolved(root);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to load generated project for development resume", e);
        }
    }

    SoftwareStudioWorkflowData loadResolved(Path root) throws IOException {
        Path metadata = root.resolve(".software-studio");
        if (Files.isSymbolicLink(metadata) || !Files.isDirectory(metadata)) {
            throw new IllegalArgumentException("Project metadata directory is missing or invalid");
        }
        String request = Files.readString(metadata.resolve("user-request.md"), StandardCharsets.UTF_8)
                .replaceFirst("(?s)^# User Request\\R\\R", "").strip();
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData(request);
        data.projectPath = root.toString();
        if (Files.isRegularFile(metadata.resolve("behavior-check.json"))) {
            data.behaviorCheckId = read(metadata, "behavior-check.json", JsonNode.class).path("checkId").asText();
        }
        data.prd = read(metadata, "prd.json", PrdDocument.class);
        data.planningDesign = read(metadata, "design.json", PlanningDesign.class);
        data.structure = data.planningDesign.toProjectStructure();
        data.contract = data.planningDesign.toProjectContract();
        data.projectProfile = profiles.resolve(data.structure);

        RunState state = runStateService.load(root);
        data.developmentModelTurnsUsed = state.modelTurnsUsed();
        data.developmentToolCallsUsed = state.toolCallsUsed();
        data.lastCheckpointHash = state.lastSourceHash();
        data.lastVerificationFailure = state.lastFailureSummary();
        data.codes = workspace.loadProjectFromDisk(root, message -> { });
        return data;
    }

    private <T> T read(Path metadata, String name, Class<T> type) throws IOException {
        Path file = metadata.resolve(name);
        if (Files.isSymbolicLink(file)) {
            throw new IOException("Linked planning artifact is not allowed: " + name);
        }
        return mapper.readValue(file.toFile(), type);
    }
}

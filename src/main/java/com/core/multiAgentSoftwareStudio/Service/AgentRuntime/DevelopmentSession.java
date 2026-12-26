package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 保存 V2 连续开发会话的工作区路径、对话历史、变更文件列表、轮次计数与持久容器句柄。
 */
public final class DevelopmentSession {
    private final Path projectRoot;
    private final SoftwareStudioWorkflowData workflowData;
    private final Consumer<String> logger;
    private final List<ToolChatMessage> messages = new ArrayList<>();
    private final Set<String> changedFiles = new LinkedHashSet<>();

    private int modelTurns;
    private int toolCalls;
    private int writeVersion;
    private boolean completed;
    private String completionSummary = "";
    private String lastCheckpointHash = "";
    private boolean lastCheckpointPassed;
    private String lastVerificationFailure = "";
    private DockerSandboxService.WorkspaceShell shell;

    public DevelopmentSession(Path projectRoot,
                              SoftwareStudioWorkflowData workflowData,
                              Consumer<String> logger) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.workflowData = workflowData;
        this.logger = logger == null ? message -> { } : logger;
        this.modelTurns = workflowData == null ? 0 : workflowData.developmentModelTurnsUsed;
        this.toolCalls = workflowData == null ? 0 : workflowData.developmentToolCallsUsed;
    }

    public Path projectRoot() { return projectRoot; }
    public SoftwareStudioWorkflowData workflowData() { return workflowData; }
    public Consumer<String> logger() { return logger; }
    public List<ToolChatMessage> messages() { return messages; }
    public Set<String> changedFiles() { return changedFiles; }
    public int modelTurns() { return modelTurns; }
    public int toolCalls() { return toolCalls; }
    public int writeVersion() { return writeVersion; }
    public boolean completed() { return completed; }
    public String completionSummary() { return completionSummary; }
    public String lastCheckpointHash() { return lastCheckpointHash; }
    public boolean lastCheckpointPassed() { return lastCheckpointPassed; }
    public String lastVerificationFailure() { return lastVerificationFailure; }
    public DockerSandboxService.WorkspaceShell shell() { return shell; }
    public void setShell(DockerSandboxService.WorkspaceShell shell) { this.shell = shell; }

    public void closeShell(DockerSandboxService sandbox) {
        if (shell != null) {
            sandbox.closeWorkspaceShell(shell);
            shell = null;
        }
    }

    public void incrementModelTurns() {
        modelTurns++;
        if (workflowData != null) {
            workflowData.developmentModelTurnsUsed = modelTurns;
        }
    }

    public void incrementToolCalls() {
        toolCalls++;
        if (workflowData != null) {
            workflowData.developmentToolCallsUsed = toolCalls;
        }
    }

    public void recordWrite(String relativePath) {
        if (relativePath != null && !relativePath.isBlank()) {
            changedFiles.add(relativePath.replace('\\', '/'));
        }
        writeVersion++;
        lastCheckpointPassed = false;
    }

    public void recordCheckpoint(String hash, boolean passed, String failureSummary) {
        lastCheckpointHash = hash == null ? "" : hash;
        lastCheckpointPassed = passed;
        lastVerificationFailure = passed ? "" : (failureSummary == null ? "" : failureSummary);
    }

    public void complete(String summary) {
        completed = true;
        completionSummary = summary == null ? "" : summary;
    }
}

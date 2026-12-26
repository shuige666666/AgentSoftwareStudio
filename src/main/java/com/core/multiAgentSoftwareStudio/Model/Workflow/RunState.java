package com.core.multiAgentSoftwareStudio.Model.Workflow;

import java.io.Serializable;

/**
 * 极简磁盘续接状态（.software-studio/run-state.json），彻底取代旧版复杂里程碑状态机。
 */
public record RunState(
        int schemaVersion,
        int modelTurnsUsed,
        int toolCallsUsed,
        String lastSourceHash,
        String lastFailureSummary,
        boolean completed
) implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int CURRENT_SCHEMA_VERSION = 2;

    public RunState {
        lastSourceHash = lastSourceHash == null ? "" : lastSourceHash;
        lastFailureSummary = lastFailureSummary == null ? "" : lastFailureSummary;
    }

    public static RunState initial() {
        return new RunState(CURRENT_SCHEMA_VERSION, 0, 0, "", "", false);
    }
}

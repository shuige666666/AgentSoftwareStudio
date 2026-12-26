package com.core.multiAgentSoftwareStudio.Model.Workflow;

import java.io.Serializable;
import java.util.Map;

/**
 * 基准报告与运行总结使用的极简 Run Journal 聚合结果。
 */
public record WorkflowRunSummary(
        int preflightChecks,
        int verificationSteps,
        int modelTurnsUsed,
        int toolCallsUsed,
        Map<FailureKind, Long> failureCounts,
        Map<String, Long> failedGateCounts) implements Serializable {

    private static final long serialVersionUID = 2L;

    public WorkflowRunSummary {
        failureCounts = failureCounts == null ? Map.of() : Map.copyOf(failureCounts);
        failedGateCounts = failedGateCounts == null ? Map.of() : Map.copyOf(failedGateCounts);
    }

    public static WorkflowRunSummary empty() {
        return new WorkflowRunSummary(0, 0, 0, 0, Map.of(), Map.of());
    }
}

package com.core.multiAgentSoftwareStudio.Model.Workflow;

import java.io.Serializable;
import java.util.List;

/**
 * 记录一次验证或门禁检查的轻量审计条目。
 */
public record WorkflowJournalEntry(
        int sequence,
        String timestamp,
        WorkflowJournalEventType eventType,
        FailureKind failureKind,
        boolean successful,
        List<String> gateIds,
        String evidence) implements Serializable {

    private static final long serialVersionUID = 2L;

    public WorkflowJournalEntry {
        gateIds = gateIds == null ? List.of() : List.copyOf(gateIds);
        evidence = evidence == null ? "" : evidence;
    }
}

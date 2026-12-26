package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectQualityPolicyResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityGateSeverity;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStepResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowJournalEntry;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowJournalEventType;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowRunSummary;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 维护轻量 Run Journal，并向运行摘要与基准报告输出聚合统计。
 */
@Service
public class RunJournalService {

    public void recordPreflight(SoftwareStudioWorkflowData data, ProjectQualityPolicyResult result) {
        List<String> failedGateIds = result == null ? List.of() : result.blockingFindings().stream()
                .map(finding -> finding.gate() == null || finding.gate().isBlank() ? "UNKNOWN" : finding.gate())
                .toList();
        FailureKind failureKind = result == null || result.passed()
                ? FailureKind.NONE
                : result.findings().stream()
                        .filter(finding -> finding.severity() == QualityGateSeverity.BLOCK)
                        .map(finding -> finding.failureKind() == null ? FailureKind.UNKNOWN : finding.failureKind())
                        .findFirst()
                        .orElse(FailureKind.UNKNOWN);
        add(data, WorkflowJournalEventType.PREFLIGHT, failureKind,
                result != null && result.passed(), failedGateIds,
                result == null ? "" : "findings=" + result.findings().size());
    }

    public void recordVerification(SoftwareStudioWorkflowData data, VerificationStepResult step) {
        WorkflowJournalEventType eventType = step.stage() == VerificationStage.TEST
                ? WorkflowJournalEventType.TEST_VERIFICATION
                : WorkflowJournalEventType.BUILD_VERIFICATION;
        add(data, eventType, step.failureKind(), step.passed(), List.of(), step.evidence());
    }

    public WorkflowRunSummary summarize(SoftwareStudioWorkflowData data) {
        if (data == null || data.runJournal == null) {
            return WorkflowRunSummary.empty();
        }
        int preflightChecks = (int) data.runJournal.stream()
                .filter(entry -> entry.eventType() == WorkflowJournalEventType.PREFLIGHT).count();
        int verificationSteps = (int) data.runJournal.stream()
                .filter(entry -> entry.eventType() == WorkflowJournalEventType.BUILD_VERIFICATION
                        || entry.eventType() == WorkflowJournalEventType.TEST_VERIFICATION)
                .count();
        Map<FailureKind, Long> failures = data.runJournal.stream()
                .filter(entry -> !entry.successful())
                .filter(entry -> entry.failureKind() != null && entry.failureKind() != FailureKind.NONE)
                .collect(Collectors.groupingBy(
                        WorkflowJournalEntry::failureKind,
                        () -> new EnumMap<>(FailureKind.class),
                        Collectors.counting()));
        Map<String, Long> failedGateCounts = data.runJournal.stream()
                .filter(entry -> entry.eventType() == WorkflowJournalEventType.PREFLIGHT)
                .flatMap(entry -> entry.gateIds().stream())
                .collect(Collectors.groupingBy(Function.identity(), LinkedHashMap::new, Collectors.counting()));
        return new WorkflowRunSummary(
                preflightChecks,
                verificationSteps,
                data.developmentModelTurnsUsed,
                data.developmentToolCallsUsed,
                failures,
                failedGateCounts);
    }

    private void add(SoftwareStudioWorkflowData data,
                     WorkflowJournalEventType eventType,
                     FailureKind failureKind,
                     boolean successful,
                     List<String> gateIds,
                     String evidence) {
        data.runJournal.add(new WorkflowJournalEntry(
                data.runJournal.size() + 1,
                Instant.now().toString(),
                eventType,
                failureKind == null ? FailureKind.UNKNOWN : failureKind,
                successful,
                gateIds,
                evidence));
    }
}

package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectQualityPolicyResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityGateSeverity;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityPolicyFinding;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RunJournalServiceTest {

    @Test
    void summarizesVerificationStepsTurnsAndFailureCounts() {
        RunJournalService service = new RunJournalService();
        VerificationResultService verificationService = new VerificationResultService();
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("test");
        data.developmentModelTurnsUsed = 12;
        data.developmentToolCallsUsed = 21;
        var build = verificationService.toStep(
                VerificationStage.BUILD,
                new SandboxExecutionResult("mvn package", 1, "COMPILATION ERROR", 1, false, null));
        service.recordVerification(data, build);

        var summary = service.summarize(data);

        assertEquals(1, summary.verificationSteps());
        assertEquals(12, summary.modelTurnsUsed());
        assertEquals(21, summary.toolCallsUsed());
        assertEquals(1L, summary.failureCounts().get(FailureKind.MAIN_COMPILE));
    }

    @Test
    void summarizesFailedGateIdsWithoutEvidence() {
        RunJournalService service = new RunJournalService();
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("test");
        service.recordPreflight(data, new ProjectQualityPolicyResult(false, List.of(
                new QualityPolicyFinding(
                        "PACKAGE_ROOT", QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT, "outside rootPackage")), List.of()));

        var summary = service.summarize(data);

        assertEquals(1, summary.preflightChecks());
        assertEquals(1L, summary.failureCounts().get(FailureKind.CONTRACT));
        assertEquals(1L, summary.failedGateCounts().get("PACKAGE_ROOT"));
    }
}

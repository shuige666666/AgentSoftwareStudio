package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStage;
import com.core.multiAgentSoftwareStudio.Model.Workflow.VerificationStepResult;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionFailure;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentRunResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentStopReason;
import com.core.multiAgentSoftwareStudio.Service.Generation.BatchGenerationService;
import com.core.multiAgentSoftwareStudio.Service.Generation.ProjectScaffoldService;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Verification.ProjectVerificationService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PersistenceNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PlanningNodeService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SoftwareStudioWorkflowServiceTest {

    @Test
    void completedDevelopmentSkipsOuterFallbackVerification() {
        Fixture fixture = fixture();
        when(fixture.generation.generateProject(any(), any())).thenAnswer(invocation -> {
            SoftwareStudioWorkflowData data = invocation.getArgument(0);
            data.success = true;
            return run(true);
        });
        var result = fixture.service.generateProjectWithResult("test", message -> { });
        assertTrue(result.platformSuccess());
        verify(fixture.checkpoint, never()).verifyCandidate(any(), any());
        verify(fixture.runState, org.mockito.Mockito.atLeastOnce()).save(any());
    }

    @Test
    void generationPreservesPublicBehaviorBinding() {
        var fixture = fixture();
        when(fixture.generation.generateProject(any(), any())).thenAnswer(invocation -> {
            SoftwareStudioWorkflowData data = invocation.getArgument(0);
            assertEquals("short-link-behavior-v1", data.behaviorCheckId);
            return run(false);
        });
        fixture.service.generateProjectWithResult("same requirement", "short-link-behavior-v1", message -> { });
    }

    @Test
    void incompleteDevelopmentRunsFallbackVerificationAndRecordsFailureInRunState() {
        Fixture fixture = fixture();
        when(fixture.generation.generateProject(any(), any())).thenReturn(run(false));

        var result = fixture.service.generateProjectWithResult("test", message -> { });

        assertFalse(result.platformSuccess());
        verify(fixture.checkpoint).verifyCandidate(any(), any());
        ArgumentCaptor<SoftwareStudioWorkflowData> saved = ArgumentCaptor.forClass(SoftwareStudioWorkflowData.class);
        verify(fixture.runState, org.mockito.Mockito.atLeast(2)).save(saved.capture());
        String lastFailure = saved.getValue().lastVerificationFailure;
        assertTrue(lastFailure.contains("Final verification sourceHash=saved-hash"), lastFailure);
        assertTrue(lastFailure.contains("NoSuchBeanDefinitionException: demo.Store"), lastFailure);
    }

    @Test
    void preservesProjectPathWhenFallbackVerificationThrows() {
        Fixture fixture = fixture();
        when(fixture.generation.generateProject(any(), any())).thenReturn(run(false));
        when(fixture.checkpoint.verifyCandidate(any(), any()))
                .thenThrow(new IllegalStateException("snapshot failed"));
        WorkflowExecutionFailure failure = assertThrows(WorkflowExecutionFailure.class,
                () -> fixture.service.generateProjectWithResult("test", message -> { }));
        assertTrue(failure.projectPath().contains("quality-first-workflow-test"));
    }

    @Test
    void replaySavedPlanningStartsFreshWorkspaceAndBudget() {
        Fixture fixture = fixture();
        SoftwareStudioWorkflowData saved = new SoftwareStudioWorkflowData("same requirement");
        saved.projectPath = "old-candidate";
        saved.developmentModelTurnsUsed = 24;
        saved.developmentToolCallsUsed = 24;
        saved.planningDesign = new PlanningDesign("SPRING_BOOT", "demo", "demo.App",
                List.of("web"), "domain", List.of(), List.of(), Map.of());
        when(fixture.resume.load("source-project")).thenReturn(saved);
        when(fixture.generation.generateProject(any(), any())).thenAnswer(invocation -> {
            SoftwareStudioWorkflowData data = invocation.getArgument(0);
            data.success = true;
            return run(true);
        });

        var result = fixture.service.generateFromSavedPlanningWithResult(
                "source-project", "same requirement", message -> { });

        ArgumentCaptor<SoftwareStudioWorkflowData> captured =
                ArgumentCaptor.forClass(SoftwareStudioWorkflowData.class);
        verify(fixture.generation).generateProject(captured.capture(), any());
        SoftwareStudioWorkflowData replay = captured.getValue();
        assertTrue(result.platformSuccess());
        assertEquals("target/quality-first-workflow-test", replay.projectPath);
        assertEquals(0, replay.developmentModelTurnsUsed);
        assertEquals(0, replay.developmentToolCallsUsed);
        assertSame(saved.planningDesign, replay.planningDesign);
        verify(fixture.planning, never()).requirements(any(), any());
        verify(fixture.planning, never()).design(any(), any());
    }

    private Fixture fixture() {
        PlanningNodeService planning = mock(PlanningNodeService.class);
        when(planning.requirements(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(planning.design(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        ProjectScaffoldService scaffold = mock(ProjectScaffoldService.class);
        when(scaffold.bootstrap(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        RunStateService runState = mock(RunStateService.class);
        DevelopmentResumeService resume = mock(DevelopmentResumeService.class);
        BatchGenerationService generation = mock(BatchGenerationService.class);
        PersistenceNodeService persistence = mock(PersistenceNodeService.class);
        when(persistence.initializeWorkspace(any(), any())).thenAnswer(invocation -> {
            SoftwareStudioWorkflowData data = invocation.getArgument(0);
            data.projectPath = "target/quality-first-workflow-test";
            return data;
        });
        when(persistence.persistPlanningArtifacts(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        ProjectVerificationService checkpoint = mock(ProjectVerificationService.class);
        when(checkpoint.verifyCandidate(any(), any())).thenReturn(
                new ProjectVerificationService.VerificationReport("FAILED", "saved-hash", "snapshot", "report.json",
                        VerificationStepResult.notRun(VerificationStage.BUILD),
                        VerificationStepResult.notRun(VerificationStage.TEST),
                        false, false, "NOT_RUN", false, List.of(), null,
                        "Final verification sourceHash=saved-hash\nObserved cause: NoSuchBeanDefinitionException: demo.Store",
                        false));

        SoftwareStudioWorkflowService service = new SoftwareStudioWorkflowService(
                planning, scaffold, runState, resume, generation, persistence, checkpoint,
                new LlmUsageMetricsService(), new RunJournalService());
        return new Fixture(service, planning, scaffold, runState, resume, generation, checkpoint);
    }

    private WorkspaceAgentRunResult run(boolean completed) {
        return new WorkspaceAgentRunResult(
                completed,
                completed ? WorkspaceAgentStopReason.COMPLETED : WorkspaceAgentStopReason.MODEL_TURN_LIMIT,
                5, 10, List.of("App.java"), "finish", "", completed ? "done" : "limit");
    }

    private record Fixture(SoftwareStudioWorkflowService service,
                           PlanningNodeService planning,
                           ProjectScaffoldService scaffold,
                           RunStateService runState,
                           DevelopmentResumeService resume,
                           BatchGenerationService generation,
                           ProjectVerificationService checkpoint) { }
}

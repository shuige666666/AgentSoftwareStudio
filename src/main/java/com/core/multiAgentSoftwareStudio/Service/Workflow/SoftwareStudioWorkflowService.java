package com.core.multiAgentSoftwareStudio.Service.Workflow;

import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkReplayMode;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionFailure;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentRunResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceCheckpointFeedback;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceCheckpointService;
import com.core.multiAgentSoftwareStudio.Service.Generation.BatchGenerationService;
import com.core.multiAgentSoftwareStudio.Service.Generation.ProjectScaffoldService;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PersistenceNodeService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.Node.PlanningNodeService;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Consumer;

import static com.core.multiAgentSoftwareStudio.Service.Workspace.PlanningArtifactPersistenceService.PlanningStage.DESIGN;
import static com.core.multiAgentSoftwareStudio.Service.Workspace.PlanningArtifactPersistenceService.PlanningStage.REQUIREMENT;

/**
 * V2 直线单会话工作流：需求摘要 -> 精简设计 -> 依赖感知脚手架 -> 连续单会话开发 -> 权威独立验证。
 */
@Service
public class SoftwareStudioWorkflowService {

    private final PlanningNodeService planningNodeService;
    private final ProjectScaffoldService projectScaffoldService;
    private final RunStateService runStateService;
    private final DevelopmentResumeService resumeService;
    private final BatchGenerationService batchGenerationService;
    private final PersistenceNodeService persistenceNodeService;
    private final WorkspaceCheckpointService checkpointService;
    private final LlmUsageMetricsService llmUsageMetricsService;
    private final RunJournalService runJournalService;

    public SoftwareStudioWorkflowService(
            PlanningNodeService planningNodeService,
            ProjectScaffoldService projectScaffoldService,
            RunStateService runStateService,
            DevelopmentResumeService resumeService,
            BatchGenerationService batchGenerationService,
            PersistenceNodeService persistenceNodeService,
            WorkspaceCheckpointService checkpointService,
            LlmUsageMetricsService llmUsageMetricsService,
            RunJournalService runJournalService) {
        this.planningNodeService = planningNodeService;
        this.projectScaffoldService = projectScaffoldService;
        this.runStateService = runStateService;
        this.resumeService = resumeService;
        this.batchGenerationService = batchGenerationService;
        this.persistenceNodeService = persistenceNodeService;
        this.checkpointService = checkpointService;
        this.llmUsageMetricsService = llmUsageMetricsService;
        this.runJournalService = runJournalService;
    }

    public List<SourceCode> generateProject(String userRequest, Consumer<String> eventListener) {
        return generateProjectWithResult(userRequest, eventListener).codes();
    }

    public WorkflowExecutionResult generateProjectWithResult(String userRequest, Consumer<String> eventListener) {
        return generateProjectWithResult(userRequest, null, eventListener);
    }

    public WorkflowExecutionResult generateProjectWithResult(String userRequest,
                                                             String behaviorCheckId,
                                                             Consumer<String> eventListener) {
        Consumer<String> logger = eventListener == null ? message -> { } : eventListener;
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData(userRequest);
        data.behaviorCheckId = behaviorCheckId;
        llmUsageMetricsService.beginTask();
        try {
            data = planningNodeService.requirements(data, logger);
            data = persistenceNodeService.initializeWorkspace(data, logger);
            data = persistenceNodeService.persistPlanningArtifacts(data, REQUIREMENT, logger);
            data = planningNodeService.design(data, logger);
            try {
                data = projectScaffoldService.bootstrap(data, logger);
            } finally {
                persistenceNodeService.persistPlanningArtifacts(data, DESIGN, logger);
            }
            return executeDevelopment(data, logger);
        } catch (RuntimeException e) {
            throw new WorkflowExecutionFailure(data.projectPath, e);
        } finally {
            logger.accept(llmUsageMetricsService.formatSummary());
        }
    }

    public WorkflowExecutionResult resumeProjectWithResult(String projectId, Consumer<String> eventListener) {
        Consumer<String> logger = eventListener == null ? message -> { } : eventListener;
        SoftwareStudioWorkflowData data = resumeService.load(projectId);
        llmUsageMetricsService.beginTask();
        try {
            logger.accept("Resuming development for " + projectId + " from saved workspace state.");
            return executeDevelopment(data, logger);
        } catch (RuntimeException e) {
            throw new WorkflowExecutionFailure(data.projectPath, e);
        } finally {
            logger.accept(llmUsageMetricsService.formatSummary());
        }
    }

    public WorkflowExecutionResult generateFromSavedPlanningWithResult(String sourceProjectId,
                                                                       String expectedRequest,
                                                                       Consumer<String> eventListener) {
        return generateFromSavedPlanningWithResult(sourceProjectId, expectedRequest,
                BenchmarkReplayMode.SAVED_PLAN, null, eventListener);
    }

    public WorkflowExecutionResult generateFromSavedPlanningWithResult(String sourceProjectId,
                                                                       String expectedRequest,
                                                                       BenchmarkReplayMode replayMode,
                                                                       Consumer<String> eventListener) {
        return generateFromSavedPlanningWithResult(sourceProjectId, expectedRequest, replayMode, null, eventListener);
    }

    public WorkflowExecutionResult generateFromSavedPlanningWithResult(String sourceProjectId,
                                                                       String expectedRequest,
                                                                       BenchmarkReplayMode replayMode,
                                                                       String behaviorCheckId,
                                                                       Consumer<String> eventListener) {
        Consumer<String> logger = eventListener == null ? message -> { } : eventListener;
        SoftwareStudioWorkflowData saved = resumeService.load(sourceProjectId);
        if (expectedRequest == null || !saved.userRequest.strip().equals(expectedRequest.strip())) {
            throw new IllegalArgumentException("Saved planning requirement does not match the benchmark case");
        }
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData(saved.userRequest);
        data.behaviorCheckId = behaviorCheckId;
        data.prd = saved.prd;
        data.planningDesign = saved.planningDesign;
        data.structure = saved.structure;
        data.contract = saved.contract;
        llmUsageMetricsService.beginTask();
        try {
            logger.accept("Replaying saved planning from " + sourceProjectId + " in a new workspace.");
            data = persistenceNodeService.initializeWorkspace(data, logger);
            data = persistenceNodeService.persistPlanningArtifacts(data, REQUIREMENT, logger);
            try {
                data = projectScaffoldService.bootstrap(data, logger);
            } finally {
                persistenceNodeService.persistPlanningArtifacts(data, DESIGN, logger);
            }
            return executeDevelopment(data, logger);
        } catch (RuntimeException e) {
            throw new WorkflowExecutionFailure(data.projectPath, e);
        } finally {
            logger.accept(llmUsageMetricsService.formatSummary());
        }
    }

    private WorkflowExecutionResult executeDevelopment(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        runStateService.save(data);
        WorkspaceAgentRunResult development = batchGenerationService.generateProject(data, logger);
        if (!development.completed()) {
            data.lastVerificationFailure = "Development stopped: " + development.stopReason()
                    + "; " + development.message();
            logger.accept("   Development stopped: " + development.stopReason()
                    + "; independently verifying preserved candidate.");
            var finalVerification = checkpointService.verifyCandidate(data, logger);
            if (!finalVerification.allowCompletion()) {
                data.lastVerificationFailure = "Development stopped: " + development.stopReason() + "\n"
                        + WorkspaceCheckpointFeedback.failureSummary(finalVerification);
            }
        } else {
            data.lastVerificationFailure = "";
        }
        if (!data.success) {
            logger.accept("Project generation finished without a passing final verification.");
        }
        runStateService.save(data);
        persistenceNodeService.persistRunSummary(data, runJournalService.summarize(data), logger);
        return result(data);
    }

    private WorkflowExecutionResult result(SoftwareStudioWorkflowData data) {
        return new WorkflowExecutionResult(
                List.copyOf(data.codes),
                data.success,
                data.projectPath,
                data.executionResult,
                data.testResult,
                List.copyOf(data.validationWarnings),
                data.pendingErrorType,
                data.currentAttempt,
                llmUsageMetricsService.snapshot(),
                data.qualityPolicyResult,
                data.verificationResult,
                runJournalService.summarize(data));
    }
}

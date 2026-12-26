package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.DevelopmentAgentRuntime;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentRunResult;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * 委托 V2 连续开发运行时在同一工作区会话中完成实现、测试、修复与权威验证。
 */
@Service
public class BatchGenerationService {

    private final DevelopmentAgentRuntime runtime;

    public BatchGenerationService(DevelopmentAgentRuntime runtime) {
        this.runtime = runtime;
    }

    public WorkspaceAgentRunResult generateProject(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        logger.accept("4. DevelopmentAgent is implementing and verifying the complete project.");
        String objective = data.milestoneState != null && data.milestoneState.active()
                ? DevelopmentMilestoneObjective.render(data)
                : DevelopmentMilestoneObjective.renderSingle(data, true);

        WorkspaceAgentRunResult result = runtime.run(data, objective, logger);
        if (!result.completed()) {
            String evidence = "Development stopped: reason=" + result.stopReason()
                    + ", modelTurns=" + result.modelTurns()
                    + ", toolCalls=" + result.toolCalls()
                    + ", changedFiles=" + result.changedFiles().size()
                    + ", lastTool=" + result.lastToolName();
            data.validationWarnings.add(evidence);
            logger.accept("   " + evidence);
        }
        return result;
    }
}

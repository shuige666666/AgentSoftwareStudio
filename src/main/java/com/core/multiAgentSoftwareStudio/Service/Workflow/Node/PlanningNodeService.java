package com.core.multiAgentSoftwareStudio.Service.Workflow.Node;

import com.core.multiAgentSoftwareStudio.Agent.PlanningAgent;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * V2 精简规划节点：需求摘要 -> 架构坐标与公开契约。
 */
@Service
public class PlanningNodeService {
    private final PlanningAgent planningAgent;

    public PlanningNodeService(PlanningAgent planningAgent) {
        this.planningAgent = planningAgent;
    }

    public SoftwareStudioWorkflowData requirements(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        logger.accept("1. PlanningAgent is summarizing required behaviors.");
        data.prd = planningAgent.summarizeRequirements(data.userRequest);
        logger.accept("   Required behaviors: " + data.prd.userStories().size() + ".");
        return data;
    }

    public SoftwareStudioWorkflowData design(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        logger.accept("2. PlanningAgent is designing architecture and public contract.");
        data.planningDesign = planningAgent.design(data.userRequest, data.prd);
        data.structure = data.planningDesign.toProjectStructure();
        data.contract = data.planningDesign.toProjectContract();
        logger.accept("   Design ready: rootPackage=" + data.planningDesign.rootPackage()
                + ", endpoints=" + data.planningDesign.endpoints().size()
                + ", pages=" + data.planningDesign.pages().size() + ".");
        return data;
    }
}

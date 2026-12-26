package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.DevelopmentAgentRuntime;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentRunResult;
import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentStopReason;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BatchGenerationServiceTest {

    @Test
    void passesFormattedProjectSpecIncludingResumeFailureToDevelopmentRuntime() {
        DevelopmentAgentRuntime runtime = mock(DevelopmentAgentRuntime.class);
        when(runtime.run(any(), anyString(), any()))
                .thenReturn(new WorkspaceAgentRunResult(true, WorkspaceAgentStopReason.COMPLETED, 4, 8, List.of(), "finish", "", "ok"));
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("build an article service");
        data.planningDesign = new PlanningDesign(
                "SPRING_BOOT", "com.example.articles", "com.example.articles.ArticlesApplication",
                List.of("web"), "Article domain",
                List.of(new ApiEndpointContract("POST", "/articles", "", "", "", "create")),
                List.of(), Map.of());
        data.lastVerificationFailure = "NoSuchBeanDefinitionException: demo.Store";

        new BatchGenerationService(runtime).generateProject(data, ignored -> { });

        ArgumentCaptor<String> objective = ArgumentCaptor.forClass(String.class);
        verify(runtime).run(eq(data), objective.capture(), any());
        assertTrue(objective.getValue().contains("POST /articles"));
        assertTrue(objective.getValue().contains("NoSuchBeanDefinitionException: demo.Store"));
        assertTrue(objective.getValue().contains("finish"));
    }
}

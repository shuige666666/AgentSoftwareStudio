package com.core.multiAgentSoftwareStudio.Agent;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanningAgentTest {

    @Test
    void summarizesRequirementsAndRepairsMissingBehaviorIdsOnce() {
        ChatLanguageModel model = mock(ChatLanguageModel.class);
        when(model.generate(anyList()))
                .thenReturn(Response.from(AiMessage.from("""
                        {"projectName":"便签","projectGoal":"记录便签","userStories":["创建便签"],"techStack":["Spring Boot"]}
                        """)))
                .thenReturn(Response.from(AiMessage.from("""
                        {"projectName":"便签","projectGoal":"记录便签",
                         "userStories":["B1: 创建便签","B2: 删除便签"],
                         "techStack":["Java 17","Spring Boot 3.2.4","H2"]}
                        """)));
        PlanningAgent agent = new PlanningAgent(model, new JsonPromptExecutor(new LlmUsageMetricsService()), new ObjectMapper());

        PrdDocument prd = agent.summarizeRequirements("做一个便签应用");

        assertEquals("便签", prd.projectName());
        assertEquals(2, prd.userStories().size());
        verify(model, times(2)).generate(anyList());
    }

    @Test
    void validatesRootPackageMainClassExplicitEndpointsAndBehaviorCoverage() {
        ChatLanguageModel model = mock(ChatLanguageModel.class);
        when(model.generate(anyList()))
                .thenReturn(Response.from(AiMessage.from("""
                        {
                          "projectType": "SPRING_BOOT",
                          "rootPackage": "com.example.notes",
                          "mainClassName": "com.other.NotesApplication",
                          "dependencies": ["web", "validation", "jpa", "h2"],
                          "domainDesign": "Note entity stored in H2 file DB",
                          "endpoints": [{"method": "GET", "path": "/api/notes", "description": "list"}],
                          "pages": [{"path": "/", "type": "STATIC_HTML", "description": "Notes SPA"}],
                          "behaviorCoverage": {"B1": ["GET /api/notes"]}
                        }
                        """)))
                .thenReturn(Response.from(AiMessage.from("""
                        {
                          "projectType": "SPRING_BOOT",
                          "rootPackage": "com.example.notes",
                          "mainClassName": "com.example.notes.NotesApplication",
                          "dependencies": ["web", "validation", "jpa", "h2"],
                          "domainDesign": "Note entity stored in H2 file DB",
                          "endpoints": [
                            {"method": "POST", "path": "/api/notes", "description": "create"},
                            {"method": "GET", "path": "/api/notes", "description": "list"}
                          ],
                          "pages": [{"path": "/", "type": "STATIC_HTML", "description": "Notes SPA"}],
                          "behaviorCoverage": {"B1": ["POST /api/notes", "GET /api/notes"]}
                        }
                        """)));
        PlanningAgent agent = new PlanningAgent(model, new JsonPromptExecutor(new LlmUsageMetricsService()), new ObjectMapper());
        PrdDocument prd = new PrdDocument("便签", "管理便签", List.of("B1: 创建并查看便签"), List.of("Spring Boot"));

        PlanningDesign design = agent.design("必须支持 POST /api/notes 创建便签", prd);

        assertEquals("com.example.notes", design.rootPackage());
        assertEquals("com.example.notes.NotesApplication", design.mainClassName());
        assertEquals(2, design.endpoints().size());
        assertTrue(design.dependencies().contains("jpa"));
        verify(model, times(2)).generate(anyList());
    }

    @Test
    void throwsWhenDesignStillViolatesRootPackageAfterRepair() {
        ChatLanguageModel model = mock(ChatLanguageModel.class);
        String invalid = """
                {
                  "projectType": "SPRING_BOOT",
                  "rootPackage": "com.example.notes",
                  "mainClassName": "com.wrong.App",
                  "dependencies": ["web"],
                  "domainDesign": "Notes",
                  "endpoints": [{"method": "GET", "path": "/api/notes"}],
                  "pages": [],
                  "behaviorCoverage": {"B1": ["GET /api/notes"]}
                }
                """;
        when(model.generate(anyList())).thenReturn(Response.from(AiMessage.from(invalid)));
        PlanningAgent agent = new PlanningAgent(model, new JsonPromptExecutor(new LlmUsageMetricsService()), new ObjectMapper());
        PrdDocument prd = new PrdDocument("便签", "目标", List.of("B1: 查看"), List.of());

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> agent.design("便签", prd));
        assertTrue(error.getMessage().contains("rootPackage"));
    }

    @Test
    void detectsMissingUserSpecifiedHttpEndpoint() {
        PlanningDesign design = new PlanningDesign(
                "SPRING_BOOT", "com.example.polls", "com.example.polls.PollsApplication",
                List.of("web"), "Polls domain",
                List.of(new com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract(
                        "GET", "/api/polls", "", "", "", "list")),
                List.of(), java.util.Map.of("B1", List.of("GET /api/polls")));
        PrdDocument prd = new PrdDocument("投票", "投票", List.of("B1: 创建投票"), List.of());

        List<String> problems = PlanningAgent.designProblems(design, prd, "请提供 POST /api/polls 和 GET /api/polls");
        assertFalse(problems.isEmpty());
        assertTrue(problems.stream().anyMatch(p -> p.contains("POST /api/polls")));
    }
}

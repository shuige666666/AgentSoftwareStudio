package com.core.multiAgentSoftwareStudio.Service.Metric;

import com.core.multiAgentSoftwareStudio.Agent.JsonPromptExecutor;
import com.core.multiAgentSoftwareStudio.Config.AiConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证 AiProperties/AiConfig 模型配置、工具开关与可选 enable_thinking 透传。 */
class ToolCallingConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(AiConfig.class)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(LlmUsageMetricsService.class)
            .withBean(JsonPromptExecutor.class)
            .withPropertyValues(
                    "spring.ai.openai.api-key=test-key",
                    "spring.ai.openai.base-url=http://localhost",
                    "studio.ai.provider=alibaba-bailian");

    @Test
    void defaultsToConfiguredSafeValuesWhenOverridesAbsent() {
        contextRunner.run(context -> {
            assertNull(context.getStartupFailure());
            var coder = context.getBean(AiConfig.CODER_MODEL_BEAN_NAME, ObservedOpenAiCompatibleChatModel.class);
            var planner = context.getBean(AiConfig.LOGIC_MODEL_BEAN_NAME, ObservedOpenAiCompatibleChatModel.class);

            assertEquals("qwen3.7-flash", coder.modelName());
            assertEquals(16384, coder.maxTokens());
            assertEquals(0.1, coder.temperature(), 0.0001);
            assertEquals(Duration.ofSeconds(240), coder.timeout());
            assertFalse(coder.parallelToolCallsEnabled());
            assertNull(coder.enableThinking());

            assertEquals("qwen3.8-max-0902", planner.modelName());
            assertEquals(8192, planner.maxTokens());
            assertEquals(0.3, planner.temperature(), 0.0001);

            var toolReq = coder.buildToolRequest(List.of(ToolChatMessage.user("inspect")), List.of());
            assertFalse(toolReq.has("enable_thinking"));
            assertFalse(toolReq.path("parallel_tool_calls").asBoolean());
        });
    }

    @Test
    void bindsCustomPlannerAndCoderPropertiesFromYaml() {
        contextRunner.withPropertyValues(
                "studio.ai.parallel-tool-calls=true",
                "studio.ai.coder.model=qwen3-coder-plus",
                "studio.ai.coder.temperature=0.05",
                "studio.ai.coder.max-tokens=32768",
                "studio.ai.coder.timeout-seconds=180",
                "studio.ai.coder.enable-thinking=false",
                "studio.ai.planner.model=deepseek-reasoner",
                "studio.ai.planner.temperature=0.2",
                "studio.ai.planner.max-tokens=12000",
                "studio.ai.planner.timeout-seconds=300",
                "studio.ai.planner.enable-thinking=true"
        ).run(context -> {
            assertNull(context.getStartupFailure());
            var coder = context.getBean(AiConfig.CODER_MODEL_BEAN_NAME, ObservedOpenAiCompatibleChatModel.class);
            var planner = context.getBean(AiConfig.LOGIC_MODEL_BEAN_NAME, ObservedOpenAiCompatibleChatModel.class);

            assertEquals("qwen3-coder-plus", coder.modelName());
            assertEquals(0.05, coder.temperature(), 0.0001);
            assertEquals(32768, coder.maxTokens());
            assertEquals(Duration.ofSeconds(180), coder.timeout());
            assertEquals(Boolean.FALSE, coder.enableThinking());

            var coderReq = coder.buildToolRequest(List.of(ToolChatMessage.user("code")), List.of());
            assertEquals("qwen3-coder-plus", coderReq.path("model").asText());
            assertEquals(32768, coderReq.path("max_tokens").asInt());
            assertTrue(coderReq.path("parallel_tool_calls").asBoolean());
            assertFalse(coderReq.path("enable_thinking").asBoolean());

            assertEquals("deepseek-reasoner", planner.modelName());
            assertEquals(12000, planner.maxTokens());
            assertEquals(Boolean.TRUE, planner.enableThinking());
            var plannerReq = planner.buildRequest(List.of(UserMessage.from("plan")));
            assertTrue(plannerReq.path("enable_thinking").asBoolean());
            assertFalse(plannerReq.has("parallel_tool_calls"));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void appliesConfiguredParallelToolCallsToBothModels(boolean enabled) {
        contextRunner.withPropertyValues("studio.ai.parallel-tool-calls=" + enabled).run(context -> {
            assertNull(context.getStartupFailure());
            for (String beanName : List.of(AiConfig.CODER_MODEL_BEAN_NAME, AiConfig.LOGIC_MODEL_BEAN_NAME)) {
                var model = context.getBean(beanName, ObservedOpenAiCompatibleChatModel.class);
                var request = model.buildToolRequest(List.of(ToolChatMessage.user("inspect")), List.of());
                assertEquals(enabled, request.path("parallel_tool_calls").asBoolean(), beanName);
                assertFalse(model.buildRequest(List.of(UserMessage.from("plan")))
                        .has("parallel_tool_calls"), beanName);
            }
        });
    }
}

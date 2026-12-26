package com.core.multiAgentSoftwareStudio.Config;

import com.core.multiAgentSoftwareStudio.Agent.JsonPromptExecutor;
import com.core.multiAgentSoftwareStudio.Agent.PlanningAgent;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Metric.ObservedOpenAiCompatibleChatModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 注册 AI 模型与规划代理；所有模型名称、温度、输出上限与超时均由 application.yml 驱动。
 */
@Configuration
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

    public static final String CODER_MODEL_BEAN_NAME = "coderModel";
    public static final String LOGIC_MODEL_BEAN_NAME = "logicModel";

    @Bean
    AiProvider aiProvider(AiProperties properties) {
        return AiProvider.fromConfig(properties.getProvider());
    }

    @Bean(name = CODER_MODEL_BEAN_NAME)
    @Primary
    ObservedOpenAiCompatibleChatModel coderModel(
            @Value("${spring.ai.openai.api-key}") String apiKey,
            @Value("${spring.ai.openai.base-url}") String baseUrl,
            ObjectMapper objectMapper,
            LlmUsageMetricsService metricsService,
            AiProvider aiProvider,
            AiProperties properties) {
        AiProperties.ModelSpec spec = properties.getCoder();
        return new ObservedOpenAiCompatibleChatModel(
                apiKey,
                baseUrl,
                spec.getModel(),
                spec.getTemperature(),
                spec.getMaxTokens(),
                spec.timeout(),
                objectMapper,
                metricsService,
                aiProvider,
                spec.isJsonOutputEnabled(),
                properties.isParallelToolCalls(),
                spec.getEnableThinking());
    }

    @Bean(name = LOGIC_MODEL_BEAN_NAME)
    ObservedOpenAiCompatibleChatModel logicModel(
            @Value("${spring.ai.openai.api-key}") String apiKey,
            @Value("${spring.ai.openai.base-url}") String baseUrl,
            ObjectMapper objectMapper,
            LlmUsageMetricsService metricsService,
            AiProvider aiProvider,
            AiProperties properties) {
        AiProperties.ModelSpec spec = properties.getPlanner();
        return new ObservedOpenAiCompatibleChatModel(
                apiKey,
                baseUrl,
                spec.getModel(),
                spec.getTemperature(),
                spec.getMaxTokens(),
                spec.timeout(),
                objectMapper,
                metricsService,
                aiProvider,
                spec.isJsonOutputEnabled(),
                properties.isParallelToolCalls(),
                spec.getEnableThinking());
    }

    @Bean
    PlanningAgent planningAgent(
            @Qualifier(LOGIC_MODEL_BEAN_NAME) ChatLanguageModel model,
            JsonPromptExecutor promptExecutor,
            ObjectMapper objectMapper) {
        return new PlanningAgent(model, promptExecutor, objectMapper);
    }
}

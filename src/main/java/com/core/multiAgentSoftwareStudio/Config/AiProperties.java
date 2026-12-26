package com.core.multiAgentSoftwareStudio.Config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 统一绑定 studio.ai.* 配置，彻底消除规划模型与开发模型的硬编码。
 */
@ConfigurationProperties(prefix = "studio.ai")
public class AiProperties {
    private String provider = "alibaba-bailian";
    private boolean parallelToolCalls = false;
    private ModelSpec planner = ModelSpec.defaultPlanner();
    private ModelSpec coder = ModelSpec.defaultCoder();

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        if (provider != null && !provider.isBlank()) {
            this.provider = provider.strip();
        }
    }

    public boolean isParallelToolCalls() {
        return parallelToolCalls;
    }

    public void setParallelToolCalls(boolean parallelToolCalls) {
        this.parallelToolCalls = parallelToolCalls;
    }

    public ModelSpec getPlanner() {
        return planner;
    }

    public void setPlanner(ModelSpec planner) {
        if (planner != null) {
            this.planner = planner;
        }
    }

    public ModelSpec getCoder() {
        return coder;
    }

    public void setCoder(ModelSpec coder) {
        if (coder != null) {
            this.coder = coder;
        }
    }

    public static class ModelSpec {
        private String model;
        private double temperature;
        private int maxTokens;
        private long timeoutSeconds;
        private boolean jsonOutputEnabled = true;
        private Boolean enableThinking;

        public ModelSpec() {
        }

        public ModelSpec(String model, double temperature, int maxTokens, long timeoutSeconds,
                         boolean jsonOutputEnabled, Boolean enableThinking) {
            this.model = model;
            this.temperature = temperature;
            this.maxTokens = maxTokens;
            this.timeoutSeconds = timeoutSeconds;
            this.jsonOutputEnabled = jsonOutputEnabled;
            this.enableThinking = enableThinking;
        }

        public static ModelSpec defaultPlanner() {
            return new ModelSpec("qwen3.8-max-0902", 0.3, 8192, 240, true, null);
        }

        public static ModelSpec defaultCoder() {
            return new ModelSpec("qwen3.7-flash", 0.1, 16384, 240, true, null);
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            if (model != null && !model.isBlank()) {
                this.model = model.strip();
            }
        }

        public double getTemperature() {
            return temperature;
        }

        public void setTemperature(double temperature) {
            this.temperature = temperature;
        }

        public int getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(int maxTokens) {
            if (maxTokens > 0) {
                this.maxTokens = maxTokens;
            }
        }

        public long getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(long timeoutSeconds) {
            if (timeoutSeconds > 0) {
                this.timeoutSeconds = timeoutSeconds;
            }
        }

        public Duration timeout() {
            return Duration.ofSeconds(Math.max(10L, timeoutSeconds));
        }

        public boolean isJsonOutputEnabled() {
            return jsonOutputEnabled;
        }

        public void setJsonOutputEnabled(boolean jsonOutputEnabled) {
            this.jsonOutputEnabled = jsonOutputEnabled;
        }

        public Boolean getEnableThinking() {
            return enableThinking;
        }

        public void setEnableThinking(Boolean enableThinking) {
            this.enableThinking = enableThinking;
        }
    }
}

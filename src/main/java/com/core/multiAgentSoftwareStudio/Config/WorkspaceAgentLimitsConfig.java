package com.core.multiAgentSoftwareStudio.Config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 统一配置 V2 单模式连续开发会话的轮次、工具调用、上下文滑窗与停滞保护参数。
 */
@Component
@ConfigurationProperties(prefix = "studio.agent-runtime")
public class WorkspaceAgentLimitsConfig {

    private SessionLimit development = new SessionLimit(60, 180);
    private StagnationPolicy stagnation = new StagnationPolicy();
    private ContextPolicy context = new ContextPolicy();

    public SessionLimit getDevelopment() { return development; }
    public void setDevelopment(SessionLimit development) { if (development != null) this.development = development; }
    public StagnationPolicy getStagnation() { return stagnation; }
    public void setStagnation(StagnationPolicy stagnation) { if (stagnation != null) this.stagnation = stagnation; }
    public ContextPolicy getContext() { return context; }
    public void setContext(ContextPolicy context) { if (context != null) this.context = context; }

    public static class SessionLimit {
        private int maxModelTurns;
        private int maxToolCalls;

        public SessionLimit() {
        }

        public SessionLimit(int maxModelTurns, int maxToolCalls) {
            this.maxModelTurns = maxModelTurns;
            this.maxToolCalls = maxToolCalls;
        }

        public int getMaxModelTurns() { return maxModelTurns; }
        public void setMaxModelTurns(int maxModelTurns) { this.maxModelTurns = requireNonNegative(maxModelTurns); }
        public int getMaxToolCalls() { return maxToolCalls; }
        public void setMaxToolCalls(int maxToolCalls) { this.maxToolCalls = requireNonNegative(maxToolCalls); }

        private int requireNonNegative(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("Workspace Agent limits must be zero or positive");
            }
            return value;
        }
    }

    /** 轻量停滞保护：拦截反复同参数调用或长时间纯只读打转。 */
    public static class StagnationPolicy {
        private int maxIdenticalToolCalls = 3;
        private int maxConsecutiveReadOnlyTurns = 6;

        public int getMaxIdenticalToolCalls() { return maxIdenticalToolCalls; }
        public void setMaxIdenticalToolCalls(int value) { this.maxIdenticalToolCalls = requirePositive(value); }
        public int getMaxConsecutiveReadOnlyTurns() { return maxConsecutiveReadOnlyTurns; }
        public void setMaxConsecutiveReadOnlyTurns(int value) { this.maxConsecutiveReadOnlyTurns = requirePositive(value); }
    }

    /** 纯 Append-Only + 滞回滑窗上下文策略：高水位触发一次压缩回落至低水位，保护远程 KV 缓存。 */
    public static class ContextPolicy {
        private int maxContextTokens = 64_000;
        private int maxWorkingContextTokens = 48_000;
        private int compactAtPercent = 75;
        private int compactTargetPercent = 55;
        private int retainedModelTurns = 4;
        private int maxToolResultChars = 10_000;

        public int getMaxContextTokens() { return maxContextTokens; }
        public void setMaxContextTokens(int value) { this.maxContextTokens = requirePositive(value); }
        public int getMaxWorkingContextTokens() { return maxWorkingContextTokens; }
        public void setMaxWorkingContextTokens(int value) { this.maxWorkingContextTokens = requirePositive(value); }
        public int getCompactAtPercent() { return compactAtPercent; }
        public void setCompactAtPercent(int value) {
            if (value < 1 || value > 100) throw new IllegalArgumentException("Context percentage must be 1-100");
            this.compactAtPercent = value;
        }
        public int getCompactTargetPercent() { return compactTargetPercent; }
        public void setCompactTargetPercent(int value) {
            if (value < 1 || value > 100) throw new IllegalArgumentException("Context percentage must be 1-100");
            this.compactTargetPercent = value;
        }
        public int getRetainedModelTurns() { return retainedModelTurns; }
        public void setRetainedModelTurns(int value) { this.retainedModelTurns = requirePositive(value); }
        public int getMaxToolResultChars() { return maxToolResultChars; }
        public void setMaxToolResultChars(int value) { this.maxToolResultChars = requirePositive(value); }
    }

    private static int requirePositive(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("Workspace Agent policy values must be positive");
        }
        return value;
    }
}

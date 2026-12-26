package com.core.multiAgentSoftwareStudio.Config;

import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentMode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 统一配置各类工作区工具会话的模型轮次和工具调用上限；0 仍可显式表示不限制。
 */
@Component
@ConfigurationProperties(prefix = "studio.agent-runtime")
public class WorkspaceAgentLimitsConfig {

    private SessionLimit implement = new SessionLimit(24, 72);
    private SessionLimit development = new SessionLimit(36, 108);
    private SessionLimit test = new SessionLimit(12, 36);
    private SessionLimit frontendIntegration = new SessionLimit(8, 24);
    private SessionLimit repairImplementation = new SessionLimit(16, 48);
    private SessionLimit repairTest = new SessionLimit(16, 48);
    private SessionLimit repairContract = new SessionLimit(16, 48);
    private StagnationPolicy stagnation = new StagnationPolicy();
    private ContextPolicy context = new ContextPolicy();
    private ValidationPolicy validation = new ValidationPolicy();

    public SessionLimit forMode(WorkspaceAgentMode mode) {
        return switch (mode) {
            case DEVELOPMENT -> development;
            case IMPLEMENT -> implement;
            case TEST -> test;
            case FRONTEND_INTEGRATION -> frontendIntegration;
            case REPAIR_IMPLEMENTATION -> repairImplementation;
            case REPAIR_TEST -> repairTest;
            case REPAIR_CONTRACT -> repairContract;
        };
    }

    public SessionLimit getImplement() { return implement; }
    public void setImplement(SessionLimit implement) { if (implement != null) this.implement = implement; }
    public SessionLimit getDevelopment() { return development; }
    public void setDevelopment(SessionLimit development) { if (development != null) this.development = development; }
    public SessionLimit getTest() { return test; }
    public void setTest(SessionLimit test) { if (test != null) this.test = test; }
    public SessionLimit getFrontendIntegration() { return frontendIntegration; }
    public void setFrontendIntegration(SessionLimit frontendIntegration) { if (frontendIntegration != null) this.frontendIntegration = frontendIntegration; }
    public SessionLimit getRepairImplementation() { return repairImplementation; }
    public void setRepairImplementation(SessionLimit repairImplementation) { if (repairImplementation != null) this.repairImplementation = repairImplementation; }
    public SessionLimit getRepairTest() { return repairTest; }
    public void setRepairTest(SessionLimit repairTest) { if (repairTest != null) this.repairTest = repairTest; }
    public SessionLimit getRepairContract() { return repairContract; }
    public void setRepairContract(SessionLimit repairContract) { if (repairContract != null) this.repairContract = repairContract; }
    public StagnationPolicy getStagnation() { return stagnation; }
    public void setStagnation(StagnationPolicy stagnation) { if (stagnation != null) this.stagnation = stagnation; }
    public ContextPolicy getContext() { return context; }
    public ValidationPolicy getValidation() { return validation; }
    public void setValidation(ValidationPolicy value) { if (value != null) validation = value; }
    public void setContext(ContextPolicy context) { if (context != null) this.context = context; }

    public static class SessionLimit {
        private int maxModelTurns;
        private int maxToolCalls;

        public SessionLimit() {
        }

        private SessionLimit(int maxModelTurns, int maxToolCalls) {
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

    /**
     * 控制单个工具会话中的无效重复，阈值只负责提前交接候选，不直接判定候选代码失败。
     */
    public static class StagnationPolicy {
        private int maxIdenticalToolCalls = 3;
        private int maxCallsWithoutNewEvidence = 8;
        private int maxRepeatedVerificationFailuresAfterEdit = 2;

        public int getMaxIdenticalToolCalls() { return maxIdenticalToolCalls; }
        public void setMaxIdenticalToolCalls(int value) { this.maxIdenticalToolCalls = requirePositive(value); }
        public int getMaxCallsWithoutNewEvidence() { return maxCallsWithoutNewEvidence; }
        public void setMaxCallsWithoutNewEvidence(int value) { this.maxCallsWithoutNewEvidence = requirePositive(value); }
        public int getMaxRepeatedVerificationFailuresAfterEdit() { return maxRepeatedVerificationFailuresAfterEdit; }
        public void setMaxRepeatedVerificationFailuresAfterEdit(int value) {
            this.maxRepeatedVerificationFailuresAfterEdit = requirePositive(value);
        }
    }

    /**
     * 按估算 token 占用压缩历史，完整工具轮次由工作预算决定保留范围。
     */
    public static class ContextPolicy {
        private int retainedModelTurns = 3;
        // 最近轮数用于优先保留正文，不是提前移出全部更早源码的硬上限。
        private int maxLatestToolResultChars = 6_000;
        private int maxContextTokens = 64_000;
        // 工作预算与模型窗口分开，避免合法但冗长的历史拖慢开发和超时重试。
        private int maxWorkingContextTokens = 48_000;
        private int compactAtPercent = 75;
        private int compactTargetPercent = 55;

        public int getRetainedModelTurns() { return retainedModelTurns; }
        public void setRetainedModelTurns(int value) { this.retainedModelTurns = requirePositive(value); }
        public int getMaxLatestToolResultChars() { return maxLatestToolResultChars; }
        public void setMaxLatestToolResultChars(int value) { this.maxLatestToolResultChars = requirePositive(value); }
        public int getMaxContextTokens() { return maxContextTokens; }
        public int getMaxWorkingContextTokens() { return maxWorkingContextTokens; }
        public void setMaxWorkingContextTokens(int value) { this.maxWorkingContextTokens = requirePositive(value); }
        public void setMaxContextTokens(int value) { this.maxContextTokens = requirePositive(value); }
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
    }

    /** 按轮次和编辑间隔验证候选，限制平台自动验证次数，避免每改一文件就全量测试。 */
    public static class ValidationPolicy {
        private boolean enabled = true;
        private int intervalTurns = 8;
        private int quietTurns = 2;
        private int maxAutomaticChecks = 3;
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { enabled = value; }
        public int getIntervalTurns() { return intervalTurns; }
        public void setIntervalTurns(int value) { intervalTurns = requirePositive(value); }
        public int getQuietTurns() { return quietTurns; }
        public void setQuietTurns(int value) { quietTurns = requirePositive(value); }
        public int getMaxAutomaticChecks() { return maxAutomaticChecks; }
        public void setMaxAutomaticChecks(int value) { maxAutomaticChecks = requirePositive(value); }
    }

    private static int requirePositive(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("Workspace Agent policy values must be positive");
        }
        return value;
    }
}

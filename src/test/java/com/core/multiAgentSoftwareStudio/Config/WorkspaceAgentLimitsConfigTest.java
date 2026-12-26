package com.core.multiAgentSoftwareStudio.Config;

import com.core.multiAgentSoftwareStudio.Service.AgentRuntime.WorkspaceAgentMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkspaceAgentLimitsConfigTest {

    @Test
    void everySessionModeHasASafeDefaultLimit() {
        WorkspaceAgentLimitsConfig config = new WorkspaceAgentLimitsConfig();

        assertLimit(config, WorkspaceAgentMode.DEVELOPMENT, 36, 108);
        assertLimit(config, WorkspaceAgentMode.IMPLEMENT, 24, 72);
        assertLimit(config, WorkspaceAgentMode.TEST, 12, 36);
        assertLimit(config, WorkspaceAgentMode.FRONTEND_INTEGRATION, 8, 24);
        assertLimit(config, WorkspaceAgentMode.REPAIR_IMPLEMENTATION, 16, 48);
        assertLimit(config, WorkspaceAgentMode.REPAIR_TEST, 16, 48);
        assertLimit(config, WorkspaceAgentMode.REPAIR_CONTRACT, 16, 48);
    }

    @Test
    void rejectsNegativeLimitsBecauseZeroAlreadyMeansUnlimited() {
        WorkspaceAgentLimitsConfig.SessionLimit limit = new WorkspaceAgentLimitsConfig.SessionLimit();

        assertThrows(IllegalArgumentException.class, () -> limit.setMaxModelTurns(-1));
        assertThrows(IllegalArgumentException.class, () -> limit.setMaxToolCalls(-1));
    }

    @Test
    void exposesDeterministicStagnationAndContextDefaults() {
        WorkspaceAgentLimitsConfig config = new WorkspaceAgentLimitsConfig();

        assertEquals(3, config.getStagnation().getMaxIdenticalToolCalls());
        assertEquals(8, config.getStagnation().getMaxCallsWithoutNewEvidence());
        assertEquals(2, config.getStagnation().getMaxRepeatedVerificationFailuresAfterEdit());
        assertEquals(64_000, config.getContext().getMaxContextTokens());
        assertEquals(48_000, config.getContext().getMaxWorkingContextTokens());
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setMaxWorkingContextTokens(0));
        assertEquals(75, config.getContext().getCompactAtPercent());
        assertEquals(55, config.getContext().getCompactTargetPercent());
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setCompactTargetPercent(0));
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setCompactTargetPercent(101));
        assertEquals(3, config.getContext().getRetainedModelTurns());
        assertEquals(6_000, config.getContext().getMaxLatestToolResultChars());
        assertThrows(IllegalArgumentException.class,
                () -> config.getStagnation().setMaxIdenticalToolCalls(0));
        assertThrows(IllegalArgumentException.class,
                () -> config.getContext().setRetainedModelTurns(0));
    }

    private void assertLimit(
            WorkspaceAgentLimitsConfig config,
            WorkspaceAgentMode mode,
            int modelTurns,
            int toolCalls) {
        assertEquals(modelTurns, config.forMode(mode).getMaxModelTurns());
        assertEquals(toolCalls, config.forMode(mode).getMaxToolCalls());
    }
}

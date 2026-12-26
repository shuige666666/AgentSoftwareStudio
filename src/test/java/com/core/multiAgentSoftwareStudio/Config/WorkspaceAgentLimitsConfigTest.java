package com.core.multiAgentSoftwareStudio.Config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkspaceAgentLimitsConfigTest {

    @Test
    void exposesSafeV2DevelopmentDefaults() {
        WorkspaceAgentLimitsConfig config = new WorkspaceAgentLimitsConfig();

        assertEquals(60, config.getDevelopment().getMaxModelTurns());
        assertEquals(120, config.getDevelopment().getMaxToolCalls());
        assertEquals(3, config.getStagnation().getMaxIdenticalToolCalls());
        assertEquals(6, config.getStagnation().getMaxConsecutiveReadOnlyTurns());
        assertEquals(64_000, config.getContext().getMaxContextTokens());
        assertEquals(48_000, config.getContext().getMaxWorkingContextTokens());
        assertEquals(75, config.getContext().getCompactAtPercent());
        assertEquals(55, config.getContext().getCompactTargetPercent());
        assertEquals(4, config.getContext().getRetainedModelTurns());
        assertEquals(10_000, config.getContext().getMaxToolResultChars());
    }

    @Test
    void rejectsInvalidBounds() {
        WorkspaceAgentLimitsConfig config = new WorkspaceAgentLimitsConfig();

        assertThrows(IllegalArgumentException.class, () -> config.getDevelopment().setMaxModelTurns(-1));
        assertThrows(IllegalArgumentException.class, () -> config.getDevelopment().setMaxToolCalls(-1));
        assertThrows(IllegalArgumentException.class, () -> config.getStagnation().setMaxIdenticalToolCalls(0));
        assertThrows(IllegalArgumentException.class, () -> config.getStagnation().setMaxConsecutiveReadOnlyTurns(0));
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setMaxWorkingContextTokens(0));
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setCompactAtPercent(0));
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setCompactTargetPercent(101));
        assertThrows(IllegalArgumentException.class, () -> config.getContext().setRetainedModelTurns(0));
    }
}

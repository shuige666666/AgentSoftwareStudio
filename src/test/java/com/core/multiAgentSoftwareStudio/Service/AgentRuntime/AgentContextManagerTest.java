package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentContextManagerTest {

    @Test
    void keepsPrefixByteIdenticalWhenWithinTriggerThreshold() {
        var policy = new WorkspaceAgentLimitsConfig.ContextPolicy();
        policy.setMaxWorkingContextTokens(48_000);
        policy.setCompactAtPercent(75);
        policy.setCompactTargetPercent(55);
        AgentContextManager manager = new AgentContextManager(policy);
        DevelopmentSession session = newSession();
        session.messages().add(ToolChatMessage.system("fixed system prompt"));
        session.messages().add(ToolChatMessage.user("fixed project spec"));
        session.messages().add(ToolChatMessage.assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"))));
        session.messages().add(ToolChatMessage.tool("c1", "{\"content\":\"<project/>\"}"));

        List<ToolChatMessage> snapshot = List.copyOf(session.messages());
        var result = manager.compactIfNeeded(session);

        assertFalse(result.compacted());
        assertEquals(snapshot, session.messages());
    }

    @Test
    void neverWipesFreshReadFileInProtectedTailEvenWhenOverBudget() {
        var policy = new WorkspaceAgentLimitsConfig.ContextPolicy();
        policy.setMaxContextTokens(2_000);
        policy.setMaxWorkingContextTokens(2_000);
        policy.setCompactAtPercent(60);
        policy.setCompactTargetPercent(40);
        policy.setRetainedModelTurns(2);
        AgentContextManager manager = new AgentContextManager(policy);
        DevelopmentSession session = newSession();
        session.messages().add(ToolChatMessage.system("sys"));
        session.messages().add(ToolChatMessage.user("spec"));

        // 3 个旧轮次（包含大体积 write_file 参数）
        for (int i = 1; i <= 3; i++) {
            String bigWrite = "{\"path\":\"src/main/java/demo/F" + i + ".java\",\"content\":\"" + "x".repeat(2_000) + "\"}";
            session.messages().add(ToolChatMessage.assistant("", List.of(new ToolCall("w" + i, "write_file", bigWrite))));
            session.messages().add(ToolChatMessage.tool("w" + i, "{\"status\":\"OK\"}"));
            session.recordWrite("src/main/java/demo/F" + i + ".java");
        }
        // 最新轮次刚刚 read_file 返回的正文（必须 100% 原封不动保留！）
        String freshSource = "1| public class NoteController {\n2|   // CRITICAL_FRESH_CONTENT\n3| }";
        session.messages().add(ToolChatMessage.assistant("", List.of(new ToolCall("r-latest", "read_file", "{\"path\":\"NoteController.java\"}"))));
        session.messages().add(ToolChatMessage.tool("r-latest", freshSource));

        var result = manager.compactIfNeeded(session);

        assertTrue(result.compacted());
        assertTrue(result.estimatedTokensAfter() < result.estimatedTokensBefore());
        ToolChatMessage lastTool = session.messages().get(session.messages().size() - 1);
        assertEquals("tool", lastTool.role());
        assertEquals("r-latest", lastTool.toolCallId());
        assertEquals(freshSource, lastTool.content());
        assertValidToolCallPairing(session.messages());
    }

    @Test
    void foldsOldWriteArgumentsBeforeArchivingAndEmitsStaticSummaryWithoutVolatileCounters() {
        var policy = new WorkspaceAgentLimitsConfig.ContextPolicy();
        policy.setMaxContextTokens(1_200);
        policy.setMaxWorkingContextTokens(1_200);
        policy.setCompactAtPercent(70);
        policy.setCompactTargetPercent(50);
        policy.setRetainedModelTurns(2);
        AgentContextManager manager = new AgentContextManager(policy);
        DevelopmentSession session = newSession();
        session.messages().add(ToolChatMessage.system("sys"));
        session.messages().add(ToolChatMessage.user("spec"));
        session.recordCheckpoint("hash-1", false, "Surefire failed on NoteControllerTest");

        for (int i = 1; i <= 6; i++) {
            String content = "line-" + i + "-" + "a".repeat(1_200);
            session.messages().add(ToolChatMessage.assistant("", List.of(
                    new ToolCall("c" + i, "write_file", "{\"path\":\"F" + i + ".java\",\"content\":\"" + content + "\"}"))));
            session.messages().add(ToolChatMessage.tool("c" + i, "{\"status\":\"OK\",\"note\":\"" + "r".repeat(600) + "\"}"));
            session.recordWrite("F" + i + ".java");
        }

        var result = manager.compactIfNeeded(session);
        assertTrue(result.compacted());
        assertEquals("sys", session.messages().get(0).content());
        assertEquals("spec", session.messages().get(1).content());
        assertTrue(session.messages().get(2).content().startsWith(AgentContextManager.COMPACTED_PREFIX));
        assertTrue(session.messages().get(2).content().contains("F1.java"));
        assertTrue(session.messages().get(2).content().contains("NoteControllerTest"));
        // 归档摘要不得写入每轮变动的剩余轮次计数器，保护后续轮次 KV 缓存
        assertFalse(session.messages().get(2).content().contains("Remaining turns"));
        assertValidToolCallPairing(session.messages());
    }

    private DevelopmentSession newSession() {
        return new DevelopmentSession(Path.of("."), new SoftwareStudioWorkflowData("demo"), m -> { });
    }

    private void assertValidToolCallPairing(List<ToolChatMessage> messages) {
        for (int i = 0; i < messages.size(); i++) {
            ToolChatMessage m = messages.get(i);
            if ("tool".equals(m.role())) {
                assertTrue(i > 0, "Orphan tool message at index 0");
                int j = i - 1;
                while (j >= 0 && "tool".equals(messages.get(j).role())) j--;
                assertTrue(j >= 0 && "assistant".equals(messages.get(j).role()), "Tool message has no assistant parent");
                String id = m.toolCallId();
                assertTrue(messages.get(j).toolCalls().stream().anyMatch(c -> c.id().equals(id)),
                        "Missing toolCallId " + id + " in assistant parent");
            }
        }
    }
}

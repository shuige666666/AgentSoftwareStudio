package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用真实历史轨迹规模零远程调用验证 Wave 1 上下文压缩与 KV 缓存前缀稳定性。 */
class WorkspaceWave1ReplayTest {
    @TempDir Path root;

    /** 复现 short-1-current Req#9：两轮大补丁 + 最新读取，压缩时折叠旧补丁并完整保留最新读取正文。 */
    @Test
    void short1Req9CompactsOldPatchesWithoutWipingFreshRead() {
        var session = devSession("a".repeat(10_000));
        addRound(session, "p1", "apply_patch", "patch-body-one-".repeat(800),
                "{\"ok\":true,\"applied\":[\"LinkController.java\",\"LinkService.java\"]}");
        addRound(session, "p2", "apply_patch", "patch-body-two-".repeat(550),
                "{\"ok\":true,\"applied\":[\"LinkRepository.java\"]}");
        String freshTest = "class LinkControllerTest { /* exact-fresh-test-body */ }\n".repeat(40);
        addRound(session, "r1", "read_files", "{\"paths\":[\"LinkControllerTest.java\"]}",
                readResponse("LinkControllerTest.java", "hash-fresh", freshTest));
        session.recordWrite("LinkController.java");

        var policy = new WorkspaceAgentLimitsConfig().getContext();
        policy.setMaxContextTokens(10_000);
        policy.setMaxWorkingContextTokens(8_000);
        policy.setCompactAtPercent(75);
        policy.setCompactTargetPercent(55);

        var result = new WorkspaceAgentContextCompactor(policy)
                .compact(session, "read_files", session.messages().getLast().content(), 18);

        assertTrue(result.compacted());
        assertTrue(session.messages().getLast().content().contains("exact-fresh-test-body"));
        assertFalse(session.messages().getLast().content().contains("contentOmitted"));
        String p1Args = findCallArgs(session.messages(), "p1");
        assertTrue(p1Args == null || p1Args.contains("\"compacted\":true"));
        assertPairs(session.messages());
    }

    /** 复现 blog-1-current Req#15：8 轮历史大补丁 + 最新读控制器，控制器正文不得被擦除。 */
    @Test
    void blog1Req15PreservesFreshControllerReadAfterEightPatches() {
        var session = devSession("b".repeat(12_000));
        for (int i = 1; i <= 8; i++) {
            addRound(session, "p" + i, "apply_patch", ("blog-patch-" + i + "-").repeat(200),
                    "{\"ok\":true,\"applied\":[\"File" + i + ".java\"]}");
        }
        String controller = "public class ArticleController { /* exact-controller */ }\n".repeat(30);
        addRound(session, "read-ctrl", "read_files", "{\"paths\":[\"ArticleController.java\"]}",
                readResponse("ArticleController.java", "ctrl-hash", controller));

        var policy = new WorkspaceAgentLimitsConfig().getContext();
        policy.setMaxContextTokens(12_000);
        policy.setMaxWorkingContextTokens(10_000);
        policy.setCompactAtPercent(75);
        policy.setCompactTargetPercent(55);

        var result = new WorkspaceAgentContextCompactor(policy)
                .compact(session, "read_files", session.messages().getLast().content(), 20);

        assertTrue(result.compacted());
        assertTrue(session.messages().getLast().content().contains("exact-controller"));
        assertFalse(session.messages().getLast().content().contains("contentOmitted"));
        assertPairs(session.messages());
    }

    /** 复现 72 轮贪吃蛇 T69->T70->T71：默认生产配置下不触发压缩；人为收紧预算时旧 16k 补丁先折叠且保留 pom.xml。 */
    @Test
    void snakeT69ToT71DoesNotCompactUnderDefaultAndProtectsPomUnderPressure() {
        String objective = "snake-objective-".repeat(500);
        String bigPatch = "snake-backend-patch-".repeat(800);
        String pom = "<project><artifactId>snake</artifactId></project>\n".repeat(30);

        // 1) 默认生产预算：完全不触发压缩
        var defaultSession = devSession(objective);
        addRound(defaultSession, "p69", "apply_patch", bigPatch,
                "{\"ok\":true,\"applied\":[\"GameController.java\",\"ScoreController.java\"]}");
        addRound(defaultSession, "r70", "read_files", "{\"paths\":[\"pom.xml\"]}",
                readResponse("pom.xml", "pom-hash", pom));
        var defaultPolicy = new WorkspaceAgentLimitsConfig().getContext();
        var defaultResult = new WorkspaceAgentContextCompactor(defaultPolicy)
                .compact(defaultSession, "read_files", defaultSession.messages().getLast().content(), 2);
        assertFalse(defaultResult.compacted());
        assertTrue(defaultSession.messages().getLast().content().contains("<artifactId>snake</artifactId>"));

        // 2) 人为收紧预算触发压缩：先折叠 16k 旧补丁，pom.xml 正文必须保留
        var tightSession = devSession(objective);
        addRound(tightSession, "p69", "apply_patch", bigPatch,
                "{\"ok\":true,\"applied\":[\"GameController.java\",\"ScoreController.java\"]}");
        addRound(tightSession, "r70", "read_files", "{\"paths\":[\"pom.xml\"]}",
                readResponse("pom.xml", "pom-hash", pom));
        var tightPolicy = new WorkspaceAgentLimitsConfig().getContext();
        tightPolicy.setMaxContextTokens(6_000);
        tightPolicy.setMaxWorkingContextTokens(5_000);
        tightPolicy.setCompactAtPercent(75);
        tightPolicy.setCompactTargetPercent(55);
        var tightResult = new WorkspaceAgentContextCompactor(tightPolicy)
                .compact(tightSession, "read_files", tightSession.messages().getLast().content(), 2);
        assertTrue(tightResult.compacted());
        assertTrue(tightSession.messages().getLast().content().contains("<artifactId>snake</artifactId>"));
        assertFalse(tightSession.messages().getLast().content().contains("contentOmitted"));
        String p69Args = findCallArgs(tightSession.messages(), "p69");
        assertTrue(p69Args != null && p69Args.contains("\"compacted\":true"));
        assertPairs(tightSession.messages());
    }

    /** KV 缓存前缀稳定性：默认预算下连续 12 轮普通读写/补丁交互不触发压缩，前缀逐条逐字一致。 */
    @Test
    void keepsPromptPrefixByteStableAcrossTwelveUncompactedTurns() {
        var session = devSession("stable-objective-".repeat(200));
        var compactor = new WorkspaceAgentContextCompactor(new WorkspaceAgentLimitsConfig().getContext());
        List<ToolChatMessage> previousPrefix = List.copyOf(session.messages());
        for (int turn = 1; turn <= 12; turn++) {
            addRound(session, "c" + turn, turn % 3 == 0 ? "apply_patch" : "read_files",
                    turn % 3 == 0 ? "{\"patch\":\"small-" + turn + "\"}" : "{\"paths\":[\"F" + turn + ".java\"]}",
                    turn % 3 == 0 ? "{\"ok\":true,\"applied\":[\"F" + turn + ".java\"]}"
                            : readResponse("F" + turn + ".java", "h" + turn, "class F" + turn + " { int x = " + turn + "; }\n"));
            var result = compactor.compact(session, turn % 3 == 0 ? "apply_patch" : "read_files",
                    session.messages().getLast().content(), 60 - turn);
            assertFalse(result.compacted(), "turn " + turn + " should not trigger compaction");
            assertEquals(previousPrefix, session.messages().subList(0, previousPrefix.size()));
            previousPrefix = List.copyOf(session.messages());
        }
        assertPairs(session.messages());
    }

    private WorkspaceAgentSession devSession(String objective) {
        var session = new WorkspaceAgentSession(root, WorkspaceAgentMode.DEVELOPMENT,
                new SoftwareStudioWorkflowData("demo"), message -> { }, Map.of(), Set.of());
        session.messages().add(ToolChatMessage.system("system-prompt"));
        session.messages().add(ToolChatMessage.user(objective));
        return session;
    }

    private void addRound(WorkspaceAgentSession session, String id, String name, String args, String result) {
        session.messages().add(ToolChatMessage.assistant("", List.of(new ToolCall(id, name, args))));
        session.messages().add(ToolChatMessage.tool(id, result));
    }

    private String readResponse(String path, String hash, String content) {
        String escaped = content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return "{\"files\":[{\"path\":\"" + path + "\",\"sha256\":\"" + hash
                + "\",\"startLine\":1,\"endLine\":40,\"totalLines\":40,\"partial\":false,\"content\":\"" + escaped + "\"}]}";
    }

    private String findCallArgs(List<ToolChatMessage> messages, String callId) {
        return messages.stream()
                .flatMap(m -> m.toolCalls().stream())
                .filter(c -> callId.equals(c.id()))
                .map(ToolCall::arguments)
                .findFirst().orElse(null);
    }

    private void assertPairs(List<ToolChatMessage> messages) {
        List<String> expected = new ArrayList<>();
        List<String> actual = new ArrayList<>();
        for (var message : messages) {
            if ("assistant".equals(message.role())) {
                assertEquals(expected, actual);
                message.toolCalls().forEach(call -> expected.add(call.id()));
            } else if ("tool".equals(message.role())) {
                actual.add(message.toolCallId());
            } else {
                assertEquals(expected, actual);
            }
        }
        assertEquals(expected, actual);
    }
}

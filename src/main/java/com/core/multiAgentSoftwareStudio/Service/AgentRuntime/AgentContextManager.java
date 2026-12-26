package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * V2 极简上下文管理器：
 * 1. 正常轮次严格 Append-Only（不改动前缀任何字节，最大化远程 Prompt KV 缓存命中）；
 * 2. 估算占用超过高水位（75%）时触发一次滞回压缩至低水位（55%）；
 * 3. 永远不修改或擦除最近 retainedModelTurns 轮（默认 4 轮）的完整交互（零“读后即焚”）。
 */
public final class AgentContextManager {
    public static final String COMPACTED_PREFIX = "[Compacted History]";
    private static final int LARGE_WRITE_ARG_THRESHOLD = 800;
    private static final int MESSAGE_OVERHEAD_TOKENS = 6;
    private static final int MAX_FAILURE_IN_SUMMARY_CHARS = 2_000;
    private static final Set<String> FOLDABLE_WRITE_TOOLS = Set.of("write_file", "edit_file");

    private final WorkspaceAgentLimitsConfig.ContextPolicy policy;
    private final ObjectMapper mapper = new ObjectMapper();
    private int archivedTurnCount;

    public record CompactionResult(
            boolean compacted,
            int messagesBefore,
            int messagesAfter,
            int estimatedTokensBefore,
            int estimatedTokensAfter,
            int workingBudgetTokens,
            boolean withinWorkingBudget,
            String reason) {
    }

    public AgentContextManager(WorkspaceAgentLimitsConfig.ContextPolicy policy) {
        this.policy = policy == null ? new WorkspaceAgentLimitsConfig.ContextPolicy() : policy;
    }

    public CompactionResult compactIfNeeded(DevelopmentSession session) {
        List<ToolChatMessage> messages = session.messages();
        int workingBudget = Math.min(policy.getMaxContextTokens(), policy.getMaxWorkingContextTokens());
        int triggerTokens = Math.max(1, (int) Math.floor(workingBudget * (policy.getCompactAtPercent() / 100.0)));
        int targetPercent = Math.min(policy.getCompactTargetPercent(), policy.getCompactAtPercent());
        int targetTokens = Math.max(1, (int) Math.floor(workingBudget * (targetPercent / 100.0)));

        int beforeCount = messages.size();
        int beforeTokens = estimateTokens(messages);
        if (beforeTokens <= triggerTokens || messages.size() <= 2) {
            return new CompactionResult(false, beforeCount, beforeCount, beforeTokens, beforeTokens,
                    workingBudget, beforeTokens <= workingBudget, "within-trigger");
        }

        // 定位固定前缀（[0]=system, [1]=project spec，以及可选的 [2]=[Compacted History]）之后的全部完整交互组。
        int historyStart = hasCompactedSummary(messages) ? 3 : 2;
        List<int[]> groups = partitionGroups(messages, historyStart);
        int protectedGroupCount = Math.max(1, policy.getRetainedModelTurns());
        if (groups.size() <= protectedGroupCount) {
            // 仅剩尾部保护轮次：绝不擦除刚读取的内容或破坏最新工作记忆。
            return new CompactionResult(false, beforeCount, beforeCount, beforeTokens, beforeTokens,
                    workingBudget, beforeTokens <= workingBudget, "protected-tail-only");
        }

        int evictableGroups = groups.size() - protectedGroupCount;
        int protectStartIndex = groups.get(evictableGroups)[0];
        boolean modified = false;

        // 第 1 步：折叠保护窗口之前旧轮次中已落盘的巨型 write_file / edit_file 参数（零信息损失）。
        for (int i = historyStart; i < protectStartIndex; i++) {
            ToolChatMessage folded = foldLargeWriteArguments(messages.get(i));
            if (folded != messages.get(i)) {
                messages.set(i, folded);
                modified = true;
            }
        }

        // 第 2 步：若仍高于低水位（55%），从最老轮次整组归档（保持 assistant + tool_calls 配对合法）。
        int droppedGroups = 0;
        if (estimateTokens(messages) > targetTokens) {
            int dropEndIndex = historyStart;
            while (droppedGroups < evictableGroups && estimateTokens(messages) > targetTokens) {
                int[] group = groups.get(droppedGroups);
                dropEndIndex = group[1];
                droppedGroups++;
                int remainingEstimate = estimateTokens(messages.subList(0, 2))
                        + estimateTokens(messages.subList(dropEndIndex, messages.size())) + 180;
                if (remainingEstimate <= targetTokens) {
                    break;
                }
            }
            if (droppedGroups > 0) {
                archivedTurnCount += droppedGroups;
                List<ToolChatMessage> rebuilt = new ArrayList<>();
                rebuilt.add(messages.get(0));
                rebuilt.add(messages.get(1));
                rebuilt.add(ToolChatMessage.user(buildStaticArchiveSummary(session, archivedTurnCount)));
                rebuilt.addAll(messages.subList(dropEndIndex, messages.size()));
                messages.clear();
                messages.addAll(rebuilt);
                modified = true;
            }
        }

        int afterTokens = estimateTokens(messages);
        String reason = droppedGroups > 0 ? "folded-and-archived" : (modified ? "folded-old-writes" : "no-op");
        return new CompactionResult(modified, beforeCount, messages.size(), beforeTokens, afterTokens,
                workingBudget, afterTokens <= workingBudget, reason);
    }

    /** 区分 ASCII（~3.5 chars/token）与非 ASCII（~1.5 chars/token）估算 token 数。 */
    public static int estimateTokens(List<ToolChatMessage> messages) {
        int total = 0;
        for (ToolChatMessage message : messages) {
            total += MESSAGE_OVERHEAD_TOKENS + estimateTextTokens(message.content());
            for (ToolCall call : message.toolCalls()) {
                total += 4 + estimateTextTokens(call.name()) + estimateTextTokens(call.arguments());
            }
        }
        return total;
    }

    public static int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int ascii = 0;
        int nonAscii = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 128) ascii++;
            else nonAscii++;
        }
        return (int) Math.ceil(ascii / 3.5 + nonAscii / 1.5);
    }

    private boolean hasCompactedSummary(List<ToolChatMessage> messages) {
        return messages.size() > 2
                && "user".equals(messages.get(2).role())
                && messages.get(2).content() != null
                && messages.get(2).content().startsWith(COMPACTED_PREFIX);
    }

    /** 将历史拆分为不可分割的交互组：assistant(tool_calls) 与其后所有对应 tool 响应同属一组。 */
    private List<int[]> partitionGroups(List<ToolChatMessage> messages, int start) {
        List<int[]> groups = new ArrayList<>();
        int index = start;
        while (index < messages.size()) {
            int end = index + 1;
            ToolChatMessage current = messages.get(index);
            if ("assistant".equals(current.role()) && !current.toolCalls().isEmpty()) {
                while (end < messages.size() && "tool".equals(messages.get(end).role())) {
                    end++;
                }
            }
            groups.add(new int[]{index, end});
            index = end;
        }
        return groups;
    }

    private ToolChatMessage foldLargeWriteArguments(ToolChatMessage message) {
        if (!"assistant".equals(message.role()) || message.toolCalls().isEmpty()) {
            return message;
        }
        boolean changed = false;
        List<ToolCall> updated = new ArrayList<>(message.toolCalls().size());
        for (ToolCall call : message.toolCalls()) {
            if (FOLDABLE_WRITE_TOOLS.contains(call.name())
                    && call.arguments() != null
                    && call.arguments().length() > LARGE_WRITE_ARG_THRESHOLD) {
                updated.add(new ToolCall(call.id(), call.name(), compactWriteArguments(call.arguments())));
                changed = true;
            } else {
                updated.add(call);
            }
        }
        return changed ? ToolChatMessage.assistant(message.content(), updated) : message;
    }

    private String compactWriteArguments(String rawArguments) {
        ObjectNode compact = mapper.createObjectNode();
        try {
            JsonNode root = mapper.readTree(rawArguments);
            String path = root.path("path").asText("");
            if (!path.isBlank()) {
                compact.put("path", path);
            }
        } catch (Exception ignored) {
            // 非法旧参数保持安全合法 JSON
        }
        compact.put("omitted", "content written to disk; use read_file if needed");
        return compact.toString();
    }

    /** 静态确定性归档摘要：不包含每轮变动的剩余轮次或最新工具名，确保归档后前缀再次稳定命中 KV 缓存。 */
    private String buildStaticArchiveSummary(DevelopmentSession session, int archivedTurns) {
        StringBuilder out = new StringBuilder(COMPACTED_PREFIX).append('\n')
                .append("Earlier conversation turns archived: ").append(archivedTurns).append(".\n")
                .append("Modified/created files currently on disk: ");
        if (session.changedFiles().isEmpty()) {
            out.append("(none yet)");
        } else {
            out.append(String.join(", ", session.changedFiles()));
        }
        out.append(".\n");
        String failure = session.lastVerificationFailure();
        if (failure != null && !failure.isBlank()) {
            String trimmed = failure.length() <= MAX_FAILURE_IN_SUMMARY_CHARS
                    ? failure
                    : failure.substring(0, MAX_FAILURE_IN_SUMMARY_CHARS) + "\n...[truncated]";
            out.append("Latest unresolved final verification failure:\n").append(trimmed).append('\n');
        }
        return out.toString();
    }
}

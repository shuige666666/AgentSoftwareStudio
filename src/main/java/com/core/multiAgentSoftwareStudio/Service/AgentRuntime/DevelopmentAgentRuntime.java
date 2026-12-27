package com.core.multiAgentSoftwareStudio.Service.AgentRuntime;

import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolCall;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolChatMessage;
import com.core.multiAgentSoftwareStudio.Model.Tool.ToolModelResponse;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.core.multiAgentSoftwareStudio.Config.AiConfig.CODER_MODEL_BEAN_NAME;

/**
 * V2 极简单模式连续开发运行时：
 * - 无周期性 8 轮自动全量验证打断；
 * - 纯 Append-Only 上下文保护 KV 缓存；
 * - 7 个低摩擦通用工具，调用 finish（或纯文本结束）触发权威独立验证并在失败时原地修复。
 */
@Service
public class DevelopmentAgentRuntime {
    private static final String SYSTEM_PROMPT = """
            You are an expert Java 17 / Spring Boot software engineer delivering a complete, runnable project inside the workspace.
            You have 7 tools:
            - list_files, search_code, read_file: inspect the workspace (read_file also reads .software-studio/ planning docs).
            - write_file: create new files or overwrite a file completely (prefer this for new files and full rewrites).
            - edit_file: make targeted exact-text replacements in existing files (no file hash needed).
            - bash: run offline Maven build/tests inside the isolated container (e.g. `mvn -o -B -ntp -llr test-compile`, `mvn -o -B -ntp -llr -Dtest=MyTest test`).
              Note: container runs offline (`--network none`). Do NOT inspect `/usr/share/maven` or add unrequested third-party libraries; stick to the pre-installed starters in `pom.xml`. Run plain `mvn` without piping through `grep` (which hides javac error details), and use `read_file` instead of `bash cat/sed`.
            - finish: call when ALL required backend endpoints, frontend pages/assets, meaningful business tests, and project-root README.md are implemented and tested.

            Working guidelines:
            1. Inspect the scaffold briefly (1-2 turns), then batch independent `write_file` calls to implement backend and frontend cleanly under the specified rootPackage.
            2. Keep shared in-memory state thread-safe (avoid check-then-act races). When file persistence is requested, explicitly configure `spring.datasource.url=jdbc:h2:file:./data/...` (WITHOUT `AUTO_SERVER=TRUE`). Use `@Valid` + `@RestControllerAdvice` for clean 400/404/409 responses.
            3. Write real business/integration tests (MockMvc or SpringBootTest covering happy paths and 400/404/409/auth edge cases), not only empty contextLoads(). Bound all `while` loops or add JUnit `@Timeout` so tests never hang.
            4. Run fast focused `mvn -o -B -ntp -llr test` via `bash` (without `grep`) after implementing core features, then write an accurate README.md (do NOT reference `./mvnw` unless wrapper files exist).
            5. Call `finish` as soon as everything works. If `finish` reports verification diagnostics, fix the root cause and call `finish` again.
            """;

    private final ToolCallingModel model;
    private final WorkspaceTools tools;
    private final DockerSandboxService sandbox;
    private final WorkspaceService workspaceService;
    private final LlmUsageMetricsService metricsService;
    private final WorkspaceAgentLimitsConfig limitsConfig;
    private final ToolCallAuditService auditService;

    public DevelopmentAgentRuntime(
            @Qualifier(CODER_MODEL_BEAN_NAME) ToolCallingModel model,
            WorkspaceTools tools,
            DockerSandboxService sandbox,
            WorkspaceService workspaceService,
            LlmUsageMetricsService metricsService,
            WorkspaceAgentLimitsConfig limitsConfig,
            ToolCallAuditService auditService) {
        this.model = model;
        this.tools = tools;
        this.sandbox = sandbox;
        this.workspaceService = workspaceService;
        this.metricsService = metricsService;
        this.limitsConfig = limitsConfig;
        this.auditService = auditService;
    }

    public WorkspaceAgentRunResult run(SoftwareStudioWorkflowData data,
                                       String objective,
                                       Consumer<String> logger) {
        if (data == null || data.projectPath == null || data.projectPath.isBlank()) {
            throw new IllegalStateException("DevelopmentAgentRuntime requires an initialized project workspace");
        }
        Path root = Path.of(data.projectPath).toAbsolutePath().normalize();
        DevelopmentSession session = new DevelopmentSession(root, data, logger);
        session.messages().add(ToolChatMessage.system(SYSTEM_PROMPT));
        session.messages().add(ToolChatMessage.user(objective == null ? "" : objective));

        int maxTurns = limitsConfig.getDevelopment().getMaxModelTurns();
        int maxToolCalls = limitsConfig.getDevelopment().getMaxToolCalls();
        int closingNudgeTurn = maxTurns > 0 ? Math.max(2, maxTurns - Math.min(6, Math.max(2, maxTurns / 6))) : -1;
        boolean closingNudgeSent = false;

        AgentContextManager contextManager = new AgentContextManager(limitsConfig.getContext());
        ToolCallAuditSession auditSession = auditService.startSession(
                session, SYSTEM_PROMPT, objective, maxTurns, maxToolCalls);

        String lastToolName = "";
        String lastToolResult = "";
        String lastCallSignature = "";
        int identicalCallStreak = 0;
        int readOnlyTurnStreak = 0;
        int stagnationNudges = 0;
        boolean retriedTimeout = false;

        try {
            for (int turn = session.modelTurns() + 1; maxTurns <= 0 || turn <= maxTurns; turn++) {
                session.logger().accept("   Tool model turn " + turn + "/" + (maxTurns <= 0 ? "unlimited" : maxTurns) + ".");

                if (closingNudgeTurn > 0 && turn == closingNudgeTurn && !closingNudgeSent) {
                    closingNudgeSent = true;
                    int remaining = maxTurns - turn + 1;
                    session.messages().add(ToolChatMessage.user(
                            "Budget reminder: " + remaining + " model turns remain. "
                                    + "Finish any remaining core files, business tests, and README.md, then call `finish`."));
                }

                AgentContextManager.CompactionResult compaction = contextManager.compactIfNeeded(session);
                if (compaction.compacted()) {
                    auditService.recordContextCompacted(auditSession, session, compaction);
                    session.logger().accept("   Context compacted: " + compaction.estimatedTokensBefore()
                            + " -> " + compaction.estimatedTokensAfter() + " estTok (" + compaction.reason() + ").");
                }

                session.incrementModelTurns();
                auditService.recordModelTurn(auditSession, session, turn);

                ToolModelResponse response;
                long callStarted = System.nanoTime();
                try {
                    response = metricsService.withCallName(
                            "DevelopmentAgent",
                            () -> model.generateWithTools(session.messages(), tools.definitions()));
                    retriedTimeout = false;
                } catch (RuntimeException e) {
                    long elapsed = (System.nanoTime() - callStarted) / 1_000_000L;
                    boolean timedOut = isTimeout(e);
                    auditService.recordModelFailure(auditSession, session, timedOut, elapsed);
                    if (timedOut && !retriedTimeout) {
                        retriedTimeout = true;
                        session.logger().accept("   Model turn timed out; retrying once.");
                        continue;
                    }
                    return finishRun(session, auditSession, WorkspaceAgentStopReason.MODEL_OR_RUNTIME_ERROR,
                            lastToolName, lastToolResult, "Model call failed: " + e.getMessage());
                }

                long elapsed = (System.nanoTime() - callStarted) / 1_000_000L;
                auditService.recordModelResponse(auditSession, session, response, elapsed);
                if (response == null || response.message() == null) {
                    return finishRun(session, auditSession, WorkspaceAgentStopReason.MODEL_RETURNED_NO_MESSAGE,
                            lastToolName, lastToolResult, "Model returned empty response.");
                }

                ToolChatMessage assistant = response.message();
                session.messages().add(assistant);

                // 无工具调用：视为开发者尝试收尾，自动触发权威最终验证；失败则反馈诊断继续修复。
                if (assistant.toolCalls().isEmpty()) {
                    lastToolName = "finish";
                    lastToolResult = tools.runFinalVerification(session,
                            assistant.content() == null || assistant.content().isBlank()
                                    ? "Developer finished without explicit finish tool call."
                                    : assistant.content());
                    if (session.completed()) {
                        return finishRun(session, auditSession, WorkspaceAgentStopReason.COMPLETED,
                                lastToolName, lastToolResult, session.completionSummary());
                    }
                    session.messages().add(ToolChatMessage.user(
                            "Automatic final verification did not pass yet:\n" + lastToolResult
                                    + "\nFix the reported issues using workspace tools, then call `finish`."));
                    readOnlyTurnStreak = 0;
                    continue;
                }

                boolean turnHadOnlyReads = true;
                boolean identicalTriggered = false;
                for (ToolCall call : assistant.toolCalls()) {
                    if (maxToolCalls > 0 && session.toolCalls() >= maxToolCalls) {
                        return finishRun(session, auditSession, WorkspaceAgentStopReason.TOOL_CALL_LIMIT,
                                lastToolName, lastToolResult, "Tool call limit reached (" + maxToolCalls + ").");
                    }
                    session.incrementToolCalls();
                    auditService.recordToolRequested(auditSession, session, call);

                    long toolStart = System.nanoTime();
                    String result = tools.execute(session, call);
                    long toolElapsed = (System.nanoTime() - toolStart) / 1_000_000L;
                    auditService.recordToolCompleted(auditSession, session, call, result, toolElapsed);

                    session.messages().add(ToolChatMessage.tool(call.id(), result));
                    lastToolName = call.name();
                    lastToolResult = result;

                    if (!tools.isInspectionOnlyCall(call, result)) {
                        turnHadOnlyReads = false;
                    }
                    String sig = call.name() + ":" + (call.arguments() == null ? "" : call.arguments().trim());
                    if (sig.equals(lastCallSignature)) {
                        identicalCallStreak++;
                    } else {
                        lastCallSignature = sig;
                        identicalCallStreak = 1;
                    }
                    if (identicalCallStreak >= limitsConfig.getStagnation().getMaxIdenticalToolCalls()) {
                        identicalTriggered = true;
                    }
                    if (session.completed()) {
                        return finishRun(session, auditSession, WorkspaceAgentStopReason.COMPLETED,
                                lastToolName, lastToolResult, session.completionSummary());
                    }
                }

                if (turnHadOnlyReads) {
                    readOnlyTurnStreak++;
                } else {
                    readOnlyTurnStreak = 0;
                    stagnationNudges = 0;
                }

                boolean readLoopTriggered = readOnlyTurnStreak >= limitsConfig.getStagnation().getMaxConsecutiveReadOnlyTurns();
                if (identicalTriggered || readLoopTriggered) {
                    stagnationNudges++;
                    String reason = identicalTriggered
                            ? "Repeated identical tool call `" + lastToolName + "` " + identicalCallStreak + " times."
                            : "Executed " + readOnlyTurnStreak + " consecutive read-only turns without writing code or running tests.";
                    if (stagnationNudges >= 2) {
                        return finishRun(session, auditSession, WorkspaceAgentStopReason.STAGNATED,
                                lastToolName, lastToolResult, "Stopped due to stagnation: " + reason);
                    }
                    String guidance = "Progress reminder: " + reason
                            + " Stop re-reading and take concrete action now (`write_file`, `edit_file`, `bash`, or `finish`).";
                    session.messages().add(ToolChatMessage.user(guidance));
                    auditService.recordRuntimeGuidance(auditSession, session, guidance);
                    readOnlyTurnStreak = 0;
                    identicalCallStreak = 0;
                }
            }

            return finishRun(session, auditSession, WorkspaceAgentStopReason.MODEL_TURN_LIMIT,
                    lastToolName, lastToolResult, "Model turn limit reached (" + maxTurns + ").");
        } finally {
            session.closeShell(sandbox);
        }
    }

    private WorkspaceAgentRunResult finishRun(DevelopmentSession session,
                                              ToolCallAuditSession auditSession,
                                              WorkspaceAgentStopReason stopReason,
                                              String lastToolName,
                                              String lastToolResult,
                                              String message) {
        session.closeShell(sandbox);
        session.workflowData().codes = workspaceService.loadProjectFromDisk(session.projectRoot(), m -> { });
        List<String> changed = new ArrayList<>(session.changedFiles());
        auditService.finishSession(auditSession, session, stopReason, changed, message);
        return new WorkspaceAgentRunResult(
                stopReason == WorkspaceAgentStopReason.COMPLETED,
                stopReason,
                session.modelTurns(),
                session.toolCalls(),
                changed,
                lastToolName,
                lastToolResult,
                message);
    }

    private boolean isTimeout(Throwable throwable) {
        Throwable cur = throwable;
        while (cur != null) {
            if (cur instanceof HttpTimeoutException) return true;
            cur = cur.getCause();
        }
        return false;
    }
}

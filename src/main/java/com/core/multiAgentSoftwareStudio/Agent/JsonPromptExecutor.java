package com.core.multiAgentSoftwareStudio.Agent;

import com.core.multiAgentSoftwareStudio.Model.Metric.LlmOutputValidationType;
import com.core.multiAgentSoftwareStudio.Service.Metric.LlmUsageMetricsService;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.springframework.stereotype.Component;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.function.Supplier;

/**
 * 轻量直连单轮 LLM 执行器，负责指标归属与单次超时重试（移除无意义的单节点 LangGraph 包装）。
 */
@Component
public class JsonPromptExecutor {
    private static final int MAX_TIMEOUT_RETRIES = 1;
    private static final long RETRY_BACKOFF_MILLIS = 1_500L;

    private final LlmUsageMetricsService metricsService;

    public JsonPromptExecutor(LlmUsageMetricsService metricsService) {
        this.metricsService = metricsService;
    }

    public String execute(ChatLanguageModel model, String prompt) {
        String callName = inferCallerAgentName();
        return metricsService.withCallName(callName, () -> invokeWithRetry(callName, () -> model.generate(prompt)));
    }

    /** 规划调用使用真实 system/user 消息。 */
    public String execute(ChatLanguageModel model, String systemPrompt, String userPrompt) {
        String callName = inferCallerAgentName();
        List<ChatMessage> messages = List.of(SystemMessage.from(systemPrompt), UserMessage.from(userPrompt));
        return metricsService.withCallName(callName,
                () -> invokeWithRetry(callName, () -> model.generate(messages).content().text()));
    }

    /** 将 Agent 层的 JSON 解析或结构校验失败汇总到当前生成任务。 */
    public void recordOutputValidationFailure(LlmOutputValidationType validationType) {
        metricsService.recordOutputValidationFailure(validationType);
    }

    private String invokeWithRetry(String callName, Supplier<String> call) {
        RuntimeException lastException = null;
        for (int attempt = 1; attempt <= MAX_TIMEOUT_RETRIES + 1; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                lastException = e;
                if (!isTimeoutError(e) || attempt > MAX_TIMEOUT_RETRIES) {
                    throw e;
                }
                System.out.println("[LLM超时重试] 阶段=" + callName
                        + " timeout retry " + attempt + "/" + MAX_TIMEOUT_RETRIES
                        + "，即将发起第 " + (attempt + 1) + " 次物理调用。");
                sleepQuietly(RETRY_BACKOFF_MILLIS * attempt);
            }
        }
        throw lastException == null ? new IllegalStateException("Unknown LLM invocation failure") : lastException;
    }

    private boolean isTimeoutError(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof HttpTimeoutException
                    || current instanceof SocketTimeoutException
                    || current instanceof InterruptedIOException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry the LLM call", e);
        }
    }

    private String inferCallerAgentName() {
        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
            String className = element.getClassName();
            if (className.startsWith("com.core.multiAgentSoftwareStudio.Agent.")
                    && className.endsWith("Agent")
                    && !className.endsWith("AbstractJsonAgent")) {
                return className.substring(className.lastIndexOf('.') + 1);
            }
        }
        return "LLM调用";
    }
}

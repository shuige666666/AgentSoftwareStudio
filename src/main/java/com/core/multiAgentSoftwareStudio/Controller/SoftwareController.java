package com.core.multiAgentSoftwareStudio.Controller;

import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkCase;
import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkRunReport;
import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkRunRequest;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Preview.PreviewStatus;
import com.core.multiAgentSoftwareStudio.Model.Response.Result;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Benchmark.BenchmarkRunnerService;
import com.core.multiAgentSoftwareStudio.Service.Preview.ProjectPreviewService;
import com.core.multiAgentSoftwareStudio.Service.SoftwareStudioService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/SoftwareStudio")
public class SoftwareController {

    private static final long DEFAULT_HEARTBEAT_INTERVAL_MILLIS = 15_000L;

    private final SoftwareStudioService softwareStudioService;
    private final BenchmarkRunnerService benchmarkRunnerService;
    private final ProjectPreviewService projectPreviewService;

    @PostMapping("/chat")
    public Result<List<SourceCode>> chat(@RequestBody Map<String, String> request) {
        String message = request.get("message");
        List<SourceCode> result = softwareStudioService.generateProject(message);
        return Result.success(result);
    }

    /**
     * 调用流接口。
     */
    @PostMapping("/stream-chat")
    public SseEmitter streamChat(@RequestBody Map<String, String> request) {
        String message = request.get("message");
        return streamWorkflow(log -> softwareStudioService.generateProjectStream(message, log));
    }

    /**
     * 从当前磁盘状态续接同一项目。
     */
    @PostMapping("/projects/{projectId}/resume")
    public SseEmitter resumeProject(@PathVariable String projectId) {
        return streamWorkflow(log -> softwareStudioService.resumeProjectStream(projectId, log));
    }

    /**
     * 初次生成与续接共用 SSE 保活心跳、结构化失败事件和预览注册。
     */
    private SseEmitter streamWorkflow(Function<Consumer<String>, WorkflowExecutionResult> work) {
        return streamWorkflow(work, DEFAULT_HEARTBEAT_INTERVAL_MILLIS);
    }

    SseEmitter streamWorkflow(Function<Consumer<String>, WorkflowExecutionResult> work,
                              long heartbeatIntervalMillis) {
        return streamWorkflow(new SseEmitter(Long.MAX_VALUE), work, heartbeatIntervalMillis);
    }

    SseEmitter streamWorkflow(SseEmitter emitter,
                              Function<Consumer<String>, WorkflowExecutionResult> work,
                              long heartbeatIntervalMillis) {
        AtomicBoolean closed = new AtomicBoolean(false);
        Object sendLock = new Object();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ScheduledExecutorService heartbeat = heartbeatIntervalMillis > 0
                ? Executors.newSingleThreadScheduledExecutor()
                : null;

        Runnable markClosed = () -> {
            closed.set(true);
            if (heartbeat != null) {
                heartbeat.shutdownNow();
            }
        };
        emitter.onCompletion(markClosed);
        emitter.onTimeout(markClosed);
        emitter.onError(ignored -> markClosed.run());

        if (heartbeat != null) {
            heartbeat.scheduleAtFixedRate(() -> {
                if (closed.get()) {
                    return;
                }
                synchronized (sendLock) {
                    if (closed.get()) {
                        return;
                    }
                    try {
                        emitter.send(SseEmitter.event().comment("keep-alive"));
                    } catch (IOException | IllegalStateException e) {
                        markClosed.run();
                    }
                }
            }, heartbeatIntervalMillis, heartbeatIntervalMillis, TimeUnit.MILLISECONDS);
        }

        executor.execute(() -> {
            try {
                sendEvent(emitter, sendLock, closed, SseEmitter.event().data("Workflow started."));
                WorkflowExecutionResult result = work.apply(log ->
                        sendEvent(emitter, sendLock, closed, SseEmitter.event().data(log == null ? "" : log)));
                if (result != null && result.platformSuccess() && result.projectPath() != null) {
                    try {
                        String projectId = projectPreviewService.registerSuccessfulProject(result.projectPath());
                        sendEvent(emitter, sendLock, closed, SseEmitter.event()
                                .name("generation-complete")
                                .data(Map.of("success", true, "projectId", projectId, "previewAvailable", true)));
                    } catch (IllegalArgumentException previewUnavailable) {
                        // 非 Spring Boot 项目仍然算生成成功，只是不展示当前类型不支持的预览入口。
                        sendEvent(emitter, sendLock, closed, SseEmitter.event()
                                .name("generation-complete")
                                .data(Map.of("success", true, "previewAvailable", false)));
                    }
                } else {
                    sendEvent(emitter, sendLock, closed, SseEmitter.event()
                            .name("generation-complete")
                            .data(Map.of("success", false, "previewAvailable", false)));
                }
                completeSafely(emitter, sendLock, closed);
            } catch (Exception e) {
                String errorMessage = conciseErrorMessage(e);
                sendEvent(emitter, sendLock, closed, SseEmitter.event()
                        .data("ERROR: Workflow failed - " + errorMessage));
                Map<String, Object> failurePayload = new LinkedHashMap<>();
                failurePayload.put("success", false);
                failurePayload.put("previewAvailable", false);
                failurePayload.put("error", errorMessage);
                sendEvent(emitter, sendLock, closed, SseEmitter.event()
                        .name("generation-complete")
                        .data(failurePayload));
                completeSafely(emitter, sendLock, closed);
            } finally {
                markClosed.run();
                executor.shutdown();
            }
        });

        return emitter;
    }

    private void sendEvent(SseEmitter emitter, Object sendLock, AtomicBoolean closed,
                           SseEmitter.SseEventBuilder event) {
        if (closed.get()) {
            return;
        }
        synchronized (sendLock) {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(event);
            } catch (IOException | IllegalStateException e) {
                closed.set(true);
            }
        }
    }

    private void completeSafely(SseEmitter emitter, Object sendLock, AtomicBoolean closed) {
        synchronized (sendLock) {
            if (closed.compareAndSet(false, true)) {
                try {
                    emitter.complete();
                } catch (IllegalStateException ignored) {
                    // 客户端已提前断开时忽略重复关闭。
                }
            }
        }
    }

    private String conciseErrorMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        if (message == null || message.isBlank()) {
            message = error.getMessage();
        }
        if (message == null || message.isBlank()) {
            return root.getClass().getSimpleName();
        }
        String singleLine = message.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= 300 ? singleLine : singleLine.substring(0, 300) + "...";
    }

    /**
     * 异步启动已经通过生成工作流的 Spring Boot 项目预览。
     */
    @PostMapping("/projects/{projectId}/preview")
    public Result<PreviewStatus> startPreview(@PathVariable String projectId) {
        try {
            return Result.success(projectPreviewService.startPreview(projectId));
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        }
    }

    /**
     * 查询预览容器状态，供前端轮询启动结果和异常退出。
     */
    @GetMapping("/projects/{projectId}/preview")
    public Result<PreviewStatus> previewStatus(@PathVariable String projectId) {
        try {
            return Result.success(projectPreviewService.getStatus(projectId));
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        }
    }

    /**
     * 显式停止预览容器并释放宿主机端口。
     */
    @DeleteMapping("/projects/{projectId}/preview")
    public Result<PreviewStatus> stopPreview(@PathVariable String projectId) {
        try {
            return Result.success(projectPreviewService.stopPreview(projectId));
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        }
    }

    /**
     * 查看基准任务，不会调用 LLM。
     */
    @PostMapping("/benchmarks/cases")
    public Result<List<BenchmarkCase>> benchmarkCases() {
        return Result.success(benchmarkRunnerService.listCases());
    }

    /**
     * 显式执行真实 LLM 基准任务；该调用会消耗模型额度并运行生成项目的验证流程。
     */
    @PostMapping("/benchmarks/run")
    public Result<BenchmarkRunReport> runBenchmarks(@RequestBody(required = false) BenchmarkRunRequest request) {
        return Result.success(benchmarkRunnerService.run(request));
    }
}

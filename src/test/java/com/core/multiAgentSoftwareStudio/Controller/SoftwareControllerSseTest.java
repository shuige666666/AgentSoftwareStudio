package com.core.multiAgentSoftwareStudio.Controller;

import com.core.multiAgentSoftwareStudio.Model.Metric.LlmUsageSnapshot;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Benchmark.BenchmarkRunnerService;
import com.core.multiAgentSoftwareStudio.Service.Preview.ProjectPreviewService;
import com.core.multiAgentSoftwareStudio.Service.SoftwareStudioService;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SoftwareControllerSseTest {

    @Test
    void sendsStructuredFailureEventAndCompletesCleanlyWhenWorkflowThrows() throws Exception {
        SoftwareController controller = new SoftwareController(
                mock(SoftwareStudioService.class),
                mock(BenchmarkRunnerService.class),
                mock(ProjectPreviewService.class));
        CapturingSseEmitter emitter = new CapturingSseEmitter();

        controller.streamWorkflow(emitter, log -> {
            log.accept("Starting planning...");
            throw new IllegalStateException("Planning timed out after 240s");
        }, 0);

        assertTrue(emitter.awaitCompleted(5, TimeUnit.SECONDS));
        String combined = String.join("\n", emitter.events);
        assertTrue(combined.contains("ERROR: Workflow failed - Planning timed out after 240s"), combined);
        assertTrue(combined.contains("generation-complete"), combined);
        assertTrue(combined.contains("success=false"), combined);
        assertTrue(combined.contains("Planning timed out after 240s"), combined);
    }

    @Test
    void emitsKeepAliveHeartbeatDuringSlowWorkflowAndCompletesWithPreview() throws Exception {
        ProjectPreviewService preview = mock(ProjectPreviewService.class);
        when(preview.registerSuccessfulProject("proj-dir")).thenReturn("proj-id");
        SoftwareController controller = new SoftwareController(
                mock(SoftwareStudioService.class),
                mock(BenchmarkRunnerService.class),
                preview);
        CapturingSseEmitter emitter = new CapturingSseEmitter();

        controller.streamWorkflow(emitter, log -> {
            try {
                Thread.sleep(120);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new WorkflowExecutionResult(
                    List.of(), true, "proj-dir", "", "", List.of(), "", 1,
                    new LlmUsageSnapshot(0, 0, 0, 0, 0, 0, 0, 0, false));
        }, 25);

        assertTrue(emitter.awaitCompleted(5, TimeUnit.SECONDS));
        String combined = String.join("\n", emitter.events);
        assertTrue(combined.contains("keep-alive"), "Expected SSE keep-alive comment: " + combined);
        assertTrue(combined.contains("proj-id"), combined);
        assertTrue(combined.contains("previewAvailable=true"), combined);
    }

    private static final class CapturingSseEmitter extends SseEmitter {
        final List<String> events = new CopyOnWriteArrayList<>();
        private final CountDownLatch completed = new CountDownLatch(1);

        CapturingSseEmitter() {
            super(Long.MAX_VALUE);
        }

        @Override
        public void send(SseEventBuilder builder) {
            for (ResponseBodyEmitter.DataWithMediaType item : builder.build()) {
                events.add(String.valueOf(item.getData()));
            }
        }

        @Override
        public void complete() {
            completed.countDown();
        }

        boolean awaitCompleted(long timeout, TimeUnit unit) throws InterruptedException {
            return completed.await(timeout, unit);
        }
    }
}

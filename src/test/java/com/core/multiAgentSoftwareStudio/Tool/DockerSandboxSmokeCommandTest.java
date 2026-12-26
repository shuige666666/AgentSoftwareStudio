package com.core.multiAgentSoftwareStudio.Tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DockerSandboxSmokeCommandTest {

    @Test
    void buildsSafeIsolatedSpringBootSmokeScriptWithJdkHttpProbeAndProcessCleanup() {
        String script = DockerSandboxService.buildSpringBootSmokeCommand(
                List.of("/", "/api/notes", "/api/notes/{id}", "http://evil.com", "/api/health"));

        assertTrue(script.contains("find /workspace/target"));
        assertTrue(script.contains("! -name '*.original'"));
        assertTrue(script.contains("/tmp/SmokeProbe.java"));
        assertTrue(script.contains("127.0.0.1:"));
        assertTrue(script.contains("trap 'kill $APP_PID"));
        assertTrue(script.contains(" '/' '/api/notes' '/api/health'"));
        assertFalse(script.contains("{id}"));
        assertFalse(script.contains("evil.com"));
    }
}

package com.core.multiAgentSoftwareStudio.Tool;

import com.github.dockerjava.api.model.Capability;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 无需 Docker Daemon，验证断网只读容器的 hostname 映射与安全边界配置。 */
class DockerSandboxServiceWorkspaceConfigTest {

    @Test
    void mapsWorkspaceHostnameToLoopbackWhileKeepingIsolation() {
        var hostConfig = new DockerSandboxService().workspaceHostConfig(List.of());

        assertEquals("none", hostConfig.getNetworkMode());
        assertEquals(Boolean.TRUE, hostConfig.getReadonlyRootfs());
        assertEquals(128L, hostConfig.getPidsLimit());
        assertNotNull(hostConfig.getCapDrop());
        assertTrue(List.of(hostConfig.getCapDrop()).contains(Capability.ALL));
        assertNotNull(hostConfig.getExtraHosts());
        assertTrue(List.of(hostConfig.getExtraHosts())
                .contains(DockerSandboxService.WORKSPACE_HOSTNAME + ":127.0.0.1"));
    }
}

package com.core.multiAgentSoftwareStudio.Tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 显式启用的真实 Docker 检查，验证非 root 挂载读写与平台元数据只读边界。
 */
@EnabledIfSystemProperty(named = "stage2.docker.smoke", matches = "true")
class DockerWorkspaceShellSmokeTest {
    @TempDir Path root;

    @Test
    void shellWritesOnlyCandidateWorkspace() throws Exception {
        Path metadata = root.resolve(".software-studio");
        Files.createDirectories(metadata);
        Files.writeString(metadata.resolve("plan.md"), "original", StandardCharsets.UTF_8);
        Path oldBuild = root.resolve("target/classes/Main.class");
        Files.createDirectories(oldBuild.getParent());
        Files.writeString(oldBuild, "old build", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion><groupId>demo</groupId>
                  <artifactId>shell-smoke</artifactId><version>1.0</version>
                  <properties><maven.compiler.release>17</maven.compiler.release></properties>
                  <build><plugins><plugin><groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version>
                  </plugin></plugins></build>
                </project>
                """, StandardCharsets.UTF_8);
        Path javaSource = root.resolve("src/main/java/demo/Smoke.java");
        Files.createDirectories(javaSource.getParent());
        Files.writeString(javaSource, "package demo; public class Smoke {}", StandardCharsets.UTF_8);
        DockerSandboxService sandbox = new DockerSandboxService();
        DockerSandboxService.WorkspaceShell shell = sandbox.startWorkspaceShell(root);
        try {
            assertTrue(Files.notExists(oldBuild));
            var write = sandbox.runWorkspaceCommand(shell,
                    "id -u && mkdir -p src/main/java && printf 'created' > src/main/java/created.txt",
                    "", 30_000);
            assertTrue(write.execution().completedSuccessfully(), write.execution().output()
                    + " " + write.execution().infrastructureError());
            assertTrue(write.execution().output().contains("1000"));
            assertEquals("created", Files.readString(root.resolve("src/main/java/created.txt")));

            var absoluteCwd = sandbox.runWorkspaceCommand(shell, "pwd", "/workspace", 30_000);
            assertTrue(absoluteCwd.execution().completedSuccessfully());
            assertTrue(absoluteCwd.execution().output().contains("/workspace"));

            var hostResolution = sandbox.runWorkspaceCommand(shell, "getent hosts \"$(hostname)\"", "/workspace", 30_000);
            assertTrue(hostResolution.execution().completedSuccessfully(), hostResolution.execution().output());
            assertTrue(hostResolution.execution().output().contains("127.0.0.1"), hostResolution.execution().output());

            // Maven 能启动 JVM 不代表 java / jar 在 PATH 中；覆盖登录 shell 曾抹去镜像 PATH 的缺陷。
            var javaTools = sandbox.runWorkspaceCommand(shell,
                    "command -v java && command -v jar && java -version && jar --version",
                    "/workspace", 30_000);
            assertTrue(javaTools.execution().completedSuccessfully(), javaTools.execution().output());
            assertTrue(javaTools.execution().output().contains("/usr/local/openjdk-17/bin/java"));
            assertTrue(javaTools.execution().output().contains("/usr/local/openjdk-17/bin/jar"));

            // 开发 Agent 常把构建输出接到 tail；前序失败必须仍报告给工具调用方。
            var pipedFailure = sandbox.runWorkspaceCommand(shell,
                    "false | tail -n 1", "/workspace", 30_000);
            assertEquals(1, pipedFailure.execution().exitCode());
            var pipedSuccess = sandbox.runWorkspaceCommand(shell,
                    "true | tail -n 1", "/workspace", 30_000);
            assertTrue(pipedSuccess.execution().completedSuccessfully());

            var build = sandbox.runWorkspaceCommand(shell, "mvn -q -DskipTests compile", "/workspace", 90_000);
            assertTrue(build.execution().completedSuccessfully(), build.execution().output()
                    + " " + build.execution().infrastructureError());
            assertTrue(Files.exists(root.resolve("target/classes/demo/Smoke.class")));

            var protectedWrite = sandbox.runWorkspaceCommand(shell,
                    "printf 'changed' > .software-studio/plan.md", "", 30_000);
            assertEquals(1, protectedWrite.execution().exitCode());
            assertEquals("original", Files.readString(metadata.resolve("plan.md")));
        } finally {
            sandbox.closeWorkspaceShell(shell);
        }
    }

    /** 正式 checkpoint 使用断网容器执行 Maven，并保留完整测试日志。 */
    @Test
    void checkpointMavenUsesIsolatedShell() throws Exception {
        Files.writeString(root.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion><groupId>demo</groupId>
                  <artifactId>checkpoint-smoke</artifactId><version>1.0</version>
                  <properties><maven.compiler.release>17</maven.compiler.release></properties>
                  <build><plugins><plugin><groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-compiler-plugin</artifactId><version>3.11.0</version>
                  </plugin></plugins></build>
                </project>
                """, StandardCharsets.UTF_8);
        Path javaSource = root.resolve("src/main/java/demo/Checkpoint.java");
        Files.createDirectories(javaSource.getParent());
        Files.writeString(javaSource, "package demo; public class Checkpoint {}", StandardCharsets.UTF_8);

        var result = new DockerSandboxService().runCheckpointMaven(root,
                "mvn -o -B -ntp -DskipTests compile");

        assertTrue(result.completedSuccessfully(), result.output() + " " + result.infrastructureError());
        assertTrue(result.output().contains("BUILD SUCCESS"));
        assertTrue(Files.exists(root.resolve("target/classes/demo/Checkpoint.class")));
    }

    /** 零 API 成本真容器验证门禁 3：真实打包 Spring Boot JAR 并在断网容器内起服 + Java 17 HTTP 探针。 */
    @Test
    void springBootRuntimeSmokeBootsAndProbesInsideIsolatedContainer() throws Exception {
        String pom = new org.springframework.core.io.ClassPathResource("project-templates/java17-spring-boot/pom.xml")
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("<groupId>com.example</groupId>", "<groupId>com.example.smoke</groupId>")
                .replace("<artifactId>generated-application</artifactId>", "<artifactId>smoke-demo</artifactId>");
        Files.writeString(root.resolve("pom.xml"), pom, StandardCharsets.UTF_8);
        Path appFile = root.resolve("src/main/java/com/example/smoke/SmokeApp.java");
        Files.createDirectories(appFile.getParent());
        Files.writeString(appFile, """
                package com.example.smoke;
                import org.springframework.boot.SpringApplication;
                import org.springframework.boot.autoconfigure.SpringBootApplication;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.RestController;

                @SpringBootApplication
                @RestController
                public class SmokeApp {
                    public static void main(String[] args) {
                        SpringApplication.run(SmokeApp.class, args);
                    }
                    @GetMapping("/api/ping")
                    public String ping() { return "pong"; }
                }
                """, StandardCharsets.UTF_8);
        Path indexHtml = root.resolve("src/main/resources/static/index.html");
        Files.createDirectories(indexHtml.getParent());
        Files.writeString(indexHtml, "<html><body>Smoke OK</body></html>", StandardCharsets.UTF_8);

        DockerSandboxService sandbox = new DockerSandboxService();
        var pkg = sandbox.runCheckpointMaven(root, "mvn -o -B -ntp -DskipTests package");
        assertTrue(pkg.completedSuccessfully(), "Package failed: " + pkg.output() + " " + pkg.infrastructureError());

        var smoke = sandbox.runSpringBootSmoke(root, java.util.List.of("/", "/api/ping"));
        assertTrue(smoke.completedSuccessfully(), "Smoke failed: " + smoke.output() + " " + smoke.infrastructureError());
        assertTrue(smoke.output().contains("SMOKE_READY"), smoke.output());
        assertTrue(smoke.output().contains("SMOKE_HTTP GET / -> 200"), smoke.output());
        assertTrue(smoke.output().contains("SMOKE_HTTP GET /api/ping -> 200"), smoke.output());
    }
}

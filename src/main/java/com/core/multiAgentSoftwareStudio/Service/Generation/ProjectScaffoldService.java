package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectScaffoldSpec;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Workflow.SandboxExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.core.multiAgentSoftwareStudio.Service.Workspace.WorkspaceService;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 按 V2 规划坐标与依赖清单生成可立即编译的 Spring Boot 骨架，并在编码前验证离线编译通过。
 */
@Service
public class ProjectScaffoldService {
    private static final String POM_TEMPLATE = "project-templates/java17-spring-boot/pom.xml";
    private final WorkspaceService workspaceService;
    private final DockerSandboxService sandbox;

    public ProjectScaffoldService(WorkspaceService workspaceService, DockerSandboxService sandbox) {
        this.workspaceService = workspaceService;
        this.sandbox = sandbox;
    }

    public SoftwareStudioWorkflowData bootstrap(SoftwareStudioWorkflowData data, Consumer<String> logger) {
        PlanningDesign design = data.planningDesign;
        if (design == null) {
            throw new IllegalStateException("Scaffold requires planningDesign");
        }
        String projectType = design.projectType();
        if (!"SPRING_BOOT".equalsIgnoreCase(projectType)) {
            logger.accept("   No Spring Boot scaffold for project type " + projectType + ".");
            return data;
        }
        String rootPackage = design.rootPackage();
        String mainClass = design.mainClassName();
        if (rootPackage == null || !rootPackage.matches("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*")) {
            throw new IllegalStateException("Scaffold needs a valid rootPackage: " + rootPackage);
        }
        if (mainClass == null || !mainClass.startsWith(rootPackage + ".")
                || !mainClass.substring(rootPackage.length() + 1).matches("[A-Za-z_$][\\w$]*")) {
            throw new IllegalStateException("Scaffold needs a mainClassName in rootPackage: " + mainClass);
        }
        Path root = Path.of(data.projectPath).toAbsolutePath().normalize();
        if (Files.exists(root.resolve("pom.xml"))) {
            throw new IllegalStateException("Scaffold target already contains pom.xml: " + root);
        }
        String className = mainClass.substring(mainClass.lastIndexOf('.') + 1);
        String packagePath = rootPackage.replace('.', '/');
        String artifactId = artifactId(data.prd == null ? null : data.prd.projectName());

        List<String> dependencies = new ArrayList<>(List.of(
                "spring-boot-starter-web", "spring-boot-starter-validation"));
        String extraDependenciesXml = "";
        if (needsJpaAndH2(data)) {
            dependencies.add("spring-boot-starter-data-jpa");
            dependencies.add("h2");
            extraDependenciesXml += """
                            <dependency>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-starter-data-jpa</artifactId>
                            </dependency>
                            <dependency>
                                <groupId>com.h2database</groupId>
                                <artifactId>h2</artifactId>
                                <scope>runtime</scope>
                            </dependency>
                    """;
        }
        if (needsThymeleaf(data)) {
            dependencies.add("spring-boot-starter-thymeleaf");
            extraDependenciesXml += """
                            <dependency>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-starter-thymeleaf</artifactId>
                            </dependency>
                    """;
        }
        if (needsWebSocket(data)) {
            dependencies.add("spring-boot-starter-websocket");
            extraDependenciesXml += """
                            <dependency>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-starter-websocket</artifactId>
                            </dependency>
                    """;
        }
        if (needsSecurity(data)) {
            dependencies.add("spring-boot-starter-security");
            extraDependenciesXml += """
                            <dependency>
                                <groupId>org.springframework.boot</groupId>
                                <artifactId>spring-boot-starter-security</artifactId>
                            </dependency>
                            <dependency>
                                <groupId>org.springframework.security</groupId>
                                <artifactId>spring-security-test</artifactId>
                                <scope>test</scope>
                            </dependency>
                    """;
        }
        dependencies.add("spring-boot-starter-test");
        data.scaffoldSpec = new ProjectScaffoldSpec(
                data.prd == null ? artifactId : data.prd.projectName(),
                rootPackage, mainClass, projectType, List.copyOf(dependencies));

        List<SourceCode> files = new ArrayList<>();
        String pom = loadPom()
                .replace("<groupId>com.example</groupId>", "<groupId>" + rootPackage + "</groupId>")
                .replace("<artifactId>generated-application</artifactId>", "<artifactId>" + artifactId + "</artifactId>");
        if (!extraDependenciesXml.isEmpty() && pom.contains("    </dependencies>")) {
            String normalizedXml = extraDependenciesXml.replace("\r\n", "\n").stripTrailing() + "\n";
            pom = pom.replace("    </dependencies>", normalizedXml + "    </dependencies>");
        }
        files.add(new SourceCode("pom.xml", "xml", pom));
        files.add(new SourceCode("src/main/java/" + packagePath + "/" + className + ".java", "java",
                "package " + rootPackage + ";\n\n"
                        + "import org.springframework.boot.SpringApplication;\n"
                        + "import org.springframework.boot.autoconfigure.SpringBootApplication;\n\n"
                        + "@SpringBootApplication\npublic class " + className + " {\n"
                        + "    public static void main(String[] args) {\n"
                        + "        SpringApplication.run(" + className + ".class, args);\n"
                        + "    }\n}\n"));
        files.add(new SourceCode("src/main/resources/application.properties", "properties",
                "spring.application.name=" + artifactId + "\n"));
        files.add(new SourceCode("src/test/java/" + packagePath + "/" + className + "ContextTest.java", "java",
                "package " + rootPackage + ";\n\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "import org.springframework.boot.test.context.SpringBootTest;\n\n"
                        + "@SpringBootTest(classes = " + className + ".class)\n"
                        + "class " + className + "ContextTest {\n"
                        + "    @Test void contextLoads() { }\n}\n"));
        files.add(new SourceCode(".gitignore", "text", "target/\n.idea/\n*.iml\n"));
        workspaceService.writeSourceFilesToDisk(root, files, logger);
        data.codes = workspaceService.loadProjectFromDisk(root, logger);

        SandboxExecutionResult build = sandbox.runCompileInSandboxWithResult(root, projectType);
        data.scaffoldBuild = build;
        logger.accept("   Scaffold compile: exit=" + build.exitCode() + ", duration="
                + build.durationMillis() + "ms, infrastructureError=" + build.infrastructureError());
        if (!build.completedSuccessfully()) {
            throw new IllegalStateException("Initial scaffold compile failed: "
                    + (build.infrastructureError() == null ? concise(build.output()) : build.infrastructureError()));
        }
        return data;
    }

    private String loadPom() {
        try {
            return new ClassPathResource(POM_TEMPLATE).getContentAsString(StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException("Unable to load Spring Boot scaffold template", e);
        }
    }

    private boolean needsJpaAndH2(SoftwareStudioWorkflowData data) {
        if (hasPlannedDependency(data, "jpa", "h2", "data-jpa", "hibernate")) return true;
        if (data.prd != null && data.prd.techStack().stream()
                .anyMatch(item -> item != null && containsAny(item.toLowerCase(Locale.ROOT),
                        "jpa", "hibernate", "spring data", "h2"))) {
            return true;
        }
        return data.planningDesign != null && data.planningDesign.domainDesign() != null
                && containsAny(data.planningDesign.domainDesign().toLowerCase(Locale.ROOT),
                        "jpa", "hibernate", "@entity", "h2");
    }

    private boolean needsThymeleaf(SoftwareStudioWorkflowData data) {
        if (hasPlannedDependency(data, "thymeleaf")) return true;
        if (data.planningDesign != null && data.planningDesign.pages().stream()
                .anyMatch(page -> page != null && page.isThymeleaf())) {
            return true;
        }
        return data.prd != null && data.prd.techStack().stream()
                .anyMatch(item -> item != null && item.toLowerCase(Locale.ROOT).contains("thymeleaf"));
    }

    private boolean needsWebSocket(SoftwareStudioWorkflowData data) {
        if (hasPlannedDependency(data, "websocket", "stomp")) return true;
        if (data.userRequest != null && containsAny(data.userRequest.toLowerCase(Locale.ROOT), "websocket", "stomp")) {
            return true;
        }
        return data.prd != null && data.prd.techStack().stream()
                .anyMatch(item -> item != null && containsAny(item.toLowerCase(Locale.ROOT), "websocket", "stomp"));
    }

    private boolean needsSecurity(SoftwareStudioWorkflowData data) {
        if (hasPlannedDependency(data, "security")) return true;
        return data.prd != null && data.prd.techStack().stream()
                .anyMatch(item -> item != null && containsAny(item.toLowerCase(Locale.ROOT),
                        "spring-boot-starter-security", "spring security"));
    }

    private boolean hasPlannedDependency(SoftwareStudioWorkflowData data, String... markers) {
        if (data.planningDesign == null || data.planningDesign.dependencies().isEmpty()) return false;
        return data.planningDesign.dependencies().stream()
                .filter(java.util.Objects::nonNull)
                .map(dep -> dep.toLowerCase(Locale.ROOT))
                .anyMatch(dep -> containsAny(dep, markers));
    }

    private boolean containsAny(String text, String... markers) {
        for (String marker : markers) {
            if (text.contains(marker)) return true;
        }
        return false;
    }

    private String artifactId(String name) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return normalized.isBlank() ? "generated-application" : normalized;
    }

    private String concise(String text) {
        if (text == null) return "";
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() > 300 ? compact.substring(0, 300) : compact;
    }
}

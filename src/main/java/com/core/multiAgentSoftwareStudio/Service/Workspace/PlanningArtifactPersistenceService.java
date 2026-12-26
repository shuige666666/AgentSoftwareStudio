package com.core.multiAgentSoftwareStudio.Service.Workspace;

import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowRunSummary;
import com.core.multiAgentSoftwareStudio.Service.Generation.ProjectSpecFormatter;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 将 V2 精简规划资料、规格说明书、运行摘要与交付报告持久化到 .software-studio/。
 */
@Service
public class PlanningArtifactPersistenceService {

    public static final String METADATA_DIRECTORY = ".software-studio";
    private static final int SCHEMA_VERSION = 2;

    private final ObjectMapper objectMapper;

    public enum PlanningStage {
        REQUIREMENT,
        DESIGN
    }

    public PlanningArtifactPersistenceService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void persistStage(SoftwareStudioWorkflowData data, PlanningStage stage, Consumer<String> logger) {
        if (data == null || data.projectPath == null || data.projectPath.isBlank()) {
            return;
        }
        Consumer<String> safeLogger = logger == null ? message -> { } : logger;
        Path metadataRoot = Path.of(data.projectPath).toAbsolutePath().normalize().resolve(METADATA_DIRECTORY);
        try {
            Files.createDirectories(metadataRoot);
            writeAtomic(metadataRoot.resolve("user-request.md"), markdownText("User Request", data.userRequest));
            writeArtifact(metadataRoot, "prd", "Product Requirements", data.prd);
            if (stage.ordinal() >= PlanningStage.DESIGN.ordinal()) {
                writeArtifact(metadataRoot, "design", "Project Design & Public Contract", data.planningDesign);
                writeAtomic(metadataRoot.resolve("project-spec.md"), ProjectSpecFormatter.render(data));
                writeJsonIfPresent(metadataRoot.resolve("scaffold-spec.json"), data.scaffoldSpec);
                writeJsonIfPresent(metadataRoot.resolve("scaffold-build.json"), data.scaffoldBuild);
            }
            writeManifest(metadataRoot);
            safeLogger.accept("   Planning artifacts persisted to " + metadataRoot + ".");
        } catch (IOException e) {
            throw new IllegalStateException("Unable to persist planning artifacts", e);
        }
    }

    public void persistRunSummary(SoftwareStudioWorkflowData data, WorkflowRunSummary summary, Consumer<String> logger) {
        if (data == null || data.projectPath == null || data.projectPath.isBlank() || summary == null) {
            return;
        }
        Consumer<String> safeLogger = logger == null ? message -> { } : logger;
        Path metadataRoot = Path.of(data.projectPath).toAbsolutePath().normalize().resolve(METADATA_DIRECTORY);
        try {
            Files.createDirectories(metadataRoot);
            writeJson(metadataRoot.resolve("run-summary.json"), summary);
            writeAtomic(metadataRoot.resolve("delivery-report.md"), deliveryReport(data));
            writeManifest(metadataRoot);
            safeLogger.accept("   Workflow run summary persisted to " + metadataRoot.resolve("run-summary.json") + ".");
        } catch (IOException e) {
            throw new IllegalStateException("Unable to persist workflow run summary", e);
        }
    }

    private String deliveryReport(SoftwareStudioWorkflowData data) {
        String build = data.verificationResult == null ? "NOT_RUN" : data.verificationResult.build().status().name();
        String test = data.verificationResult == null ? "NOT_RUN" : data.verificationResult.test().status().name();
        boolean hasReadme = data.codes.stream().anyMatch(c -> c != null && "README.md".equalsIgnoreCase(c.filename()));
        StringBuilder report = new StringBuilder("# 项目交付报告\n\n")
                .append("- 最终结果：").append(data.success ? "通过" : "未通过").append('\n')
                .append("- 编译打包：").append(build).append('\n')
                .append("- 全量测试：").append(test).append('\n')
                .append("- 模型轮次 / 工具调用：").append(data.developmentModelTurnsUsed)
                .append(" / ").append(data.developmentToolCallsUsed).append('\n')
                .append("- 受检源码 SHA-256：")
                .append(data.lastCheckpointHash == null ? "未生成" : data.lastCheckpointHash).append('\n')
                .append("- 验证报告路径：")
                .append(data.lastCheckpointReportPath == null ? "未生成" : data.lastCheckpointReportPath)
                .append("\n\n## 实际交付文件\n\n");
        if (data.codes.isEmpty()) {
            report.append("未读取到源码文件。\n");
        } else {
            data.codes.stream().filter(code -> code != null && code.filename() != null)
                    .map(code -> code.filename().replace('\\', '/')).distinct().sorted()
                    .forEach(path -> report.append("- ").append(path).append('\n'));
        }
        report.append("\n## 运行与验证\n\n")
                .append(hasReadme
                        ? "项目的具体运行方式见根目录 README.md；Maven 工程可执行 `mvn test`。\n"
                        : "当前产物尚未包含根目录 README.md；Maven 工程可执行 `mvn test`。\n")
                .append("\n## 已知限制与警告\n\n");
        if (data.validationWarnings.isEmpty()) {
            report.append("本次未记录额外警告。\n");
        } else {
            data.validationWarnings.forEach(warning -> report.append("- ").append(warning).append('\n'));
        }
        return report.toString();
    }

    private void writeArtifact(Path root, String basename, String title, Object value) throws IOException {
        if (value == null) return;
        String json = prettyJson(value);
        writeAtomic(root.resolve(basename + ".json"), json + System.lineSeparator());
        writeAtomic(root.resolve(basename + ".md"), markdownJson(title, json));
    }

    private void writeJsonIfPresent(Path path, Object value) throws IOException {
        if (value != null) writeJson(path, value);
    }

    private void writeJson(Path path, Object value) throws IOException {
        writeAtomic(path, prettyJson(value) + System.lineSeparator());
    }

    private String prettyJson(Object value) throws JsonProcessingException {
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
    }

    private String markdownText(String title, String content) {
        return "# " + title + "\n\n" + (content == null ? "" : content.strip()) + "\n";
    }

    private String markdownJson(String title, String json) {
        return "# " + title + "\n\n```json\n" + json + "\n```\n";
    }

    private void writeManifest(Path metadataRoot) throws IOException {
        List<String> artifacts = new ArrayList<>();
        try (var stream = Files.list(metadataRoot)) {
            stream.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> !name.equals("manifest.json"))
                    .sorted()
                    .forEach(artifacts::add);
        }
        ObjectNode manifest = objectMapper.createObjectNode();
        manifest.put("schemaVersion", SCHEMA_VERSION);
        manifest.put("updatedAt", OffsetDateTime.now().toString());
        ArrayNode files = manifest.putArray("artifacts");
        artifacts.forEach(files::add);
        writeJson(metadataRoot.resolve("manifest.json"), manifest);
    }

    private void writeAtomic(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.writeString(temporary, content == null ? "" : content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

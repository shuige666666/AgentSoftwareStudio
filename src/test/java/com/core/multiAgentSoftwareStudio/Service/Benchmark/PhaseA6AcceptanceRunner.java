package com.core.multiAgentSoftwareStudio.Service.Benchmark;

import com.core.multiAgentSoftwareStudio.Config.AiProperties;
import com.core.multiAgentSoftwareStudio.Config.WorkspaceAgentLimitsConfig;
import com.core.multiAgentSoftwareStudio.Model.Benchmark.BenchmarkRunRequest;
import com.core.multiAgentSoftwareStudio.Model.Workflow.WorkflowExecutionResult;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowService;
import com.core.multiAgentSoftwareStudio.SoftwareStudioApplication;
import com.core.multiAgentSoftwareStudio.Tool.DockerSandboxService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase A6 有界端到端验收与模型标定入口（普通 main 方法，不会被 mvn test 自动执行）。
 * 用法：<log-root> <slot-name> <short|poll|blog|notes|snake> [coder-model-override] [planner-model-override]
 */
public final class PhaseA6AcceptanceRunner {
    private static final Map<String, String> BENCHMARK_CASES = Map.of(
            "short", "url-shortener-behavior-v1",
            "poll", "poll-system-behavior-v1",
            "blog", "blog-form-behavior-v1");
    private static final Map<String, String> FREE_PROMPTS = Map.of(
            "notes", "生成一个简易的便签和记事本程序，要包含前后端",
            "snake", "生成一个简易的贪吃蛇小游戏，要包含前后端");

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > 5) {
            throw new IllegalArgumentException(
                    "Usage: PhaseA6AcceptanceRunner <log-root> <slot-name> <short|poll|blog|notes|snake> [coder-model] [planner-model]");
        }
        Path logRoot = Path.of(args[0]).toAbsolutePath().normalize();
        String slotName = args[1].trim();
        String caseKey = args[2].trim().toLowerCase();
        if (!BENCHMARK_CASES.containsKey(caseKey) && !FREE_PROMPTS.containsKey(caseKey)) {
            throw new IllegalArgumentException("Unknown case key: " + caseKey);
        }
        String coderOverride = args.length >= 4 && !args[3].isBlank() ? args[3].trim() : null;
        String plannerOverride = args.length >= 5 && !args[4].isBlank() ? args[4].trim() : null;

        Files.createDirectories(logRoot);
        Path slotDir = logRoot.resolve(slotName);
        if (Files.exists(slotDir)) {
            throw new IllegalStateException("Refusing to overwrite existing slot directory: " + slotDir);
        }
        Files.createDirectories(slotDir);

        List<String> springArgs = new ArrayList<>();
        springArgs.add("--spring.main.banner-mode=off");
        springArgs.add("--studio.agent-runtime.audit.root-directory=" + slotDir.resolve("audit"));
        if (coderOverride != null) {
            springArgs.add("--studio.ai.coder.model=" + coderOverride);
        }
        if (plannerOverride != null) {
            springArgs.add("--studio.ai.planner.model=" + plannerOverride);
        }

        ObjectMapper mapper = new ObjectMapper();
        long startedNanos = System.nanoTime();
        Instant startedAt = Instant.now();

        SpringApplication app = new SpringApplication(SoftwareStudioApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);

        try (var context = app.run(springArgs.toArray(String[]::new))) {
            if (!context.getBean(DockerSandboxService.class).isDockerAvailable()) {
                throw new IllegalStateException("Docker must be available before starting Phase A6 run.");
            }
            AiProperties aiProps = context.getBean(AiProperties.class);
            WorkspaceAgentLimitsConfig limits = context.getBean(WorkspaceAgentLimitsConfig.class);

            Map<String, Object> conditions = new LinkedHashMap<>();
            conditions.put("slotName", slotName);
            conditions.put("caseKey", caseKey);
            conditions.put("caseIdOrPrompt", BENCHMARK_CASES.getOrDefault(caseKey, FREE_PROMPTS.get(caseKey)));
            conditions.put("provider", aiProps.getProvider());
            conditions.put("plannerModel", aiProps.getPlanner().getModel());
            conditions.put("plannerTemperature", aiProps.getPlanner().getTemperature());
            conditions.put("plannerMaxTokens", aiProps.getPlanner().getMaxTokens());
            conditions.put("plannerTimeoutSeconds", aiProps.getPlanner().getTimeoutSeconds());
            conditions.put("coderModel", aiProps.getCoder().getModel());
            conditions.put("coderTemperature", aiProps.getCoder().getTemperature());
            conditions.put("coderMaxTokens", aiProps.getCoder().getMaxTokens());
            conditions.put("coderTimeoutSeconds", aiProps.getCoder().getTimeoutSeconds());
            conditions.put("parallelToolCalls", aiProps.isParallelToolCalls());
            conditions.put("maxModelTurns", limits.getDevelopment().getMaxModelTurns());
            conditions.put("maxToolCalls", limits.getDevelopment().getMaxToolCalls());
            conditions.put("startedAt", startedAt.toString());
            mapper.writerWithDefaultPrettyPrinter().writeValue(slotDir.resolve("conditions.json").toFile(), conditions);
            System.out.println("PHASE_A6_START slot=" + slotName + " case=" + caseKey
                    + " planner=" + aiProps.getPlanner().getModel()
                    + " coder=" + aiProps.getCoder().getModel()
                    + " maxTurns=" + limits.getDevelopment().getMaxModelTurns());

            if (BENCHMARK_CASES.containsKey(caseKey)) {
                String caseId = BENCHMARK_CASES.get(caseKey);
                var report = context.getBean(BenchmarkRunnerService.class)
                        .run(new BenchmarkRunRequest(List.of(caseId), 1, Map.of()));
                long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;
                Map<String, Object> wrapped = new LinkedHashMap<>();
                wrapped.put("slotName", slotName);
                wrapped.put("caseKey", caseKey);
                wrapped.put("elapsedMillis", elapsedMillis);
                wrapped.put("finishedAt", Instant.now().toString());
                wrapped.put("benchmarkReport", report);
                mapper.writerWithDefaultPrettyPrinter().writeValue(slotDir.resolve("result.json").toFile(), wrapped);
                System.out.println("PHASE_A6_DONE slot=" + slotName
                        + " report=" + report.reportPath()
                        + " fullWorkflowSuccessRate=" + report.fullWorkflowSuccessRate()
                        + " elapsedMillis=" + elapsedMillis);
            } else {
                String prompt = FREE_PROMPTS.get(caseKey);
                WorkflowExecutionResult execution = context.getBean(SoftwareStudioWorkflowService.class)
                        .generateProjectWithResult(prompt, System.out::println);
                long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("slotName", slotName);
                summary.put("caseKey", caseKey);
                summary.put("elapsedMillis", elapsedMillis);
                summary.put("finishedAt", Instant.now().toString());
                summary.put("platformSuccess", execution.platformSuccess());
                summary.put("projectPath", execution.projectPath());
                summary.put("usage", execution.usage());
                summary.put("runSummary", execution.runSummary());
                summary.put("qualityPolicyResult", execution.qualityPolicyResult());
                summary.put("verification", execution.verification());
                summary.put("validationWarnings", execution.validationWarnings());
                mapper.writerWithDefaultPrettyPrinter().writeValue(slotDir.resolve("result.json").toFile(), summary);
                System.out.println("PHASE_A6_DONE slot=" + slotName
                        + " projectPath=" + execution.projectPath()
                        + " platformSuccess=" + execution.platformSuccess()
                        + " elapsedMillis=" + elapsedMillis);
            }
        } catch (Throwable error) {
            long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;
            StringWriter sw = new StringWriter();
            error.printStackTrace(new PrintWriter(sw));
            Files.writeString(slotDir.resolve("error.txt"), sw.toString(), StandardCharsets.UTF_8);
            System.err.println("PHASE_A6_ERROR slot=" + slotName
                    + " elapsedMillis=" + elapsedMillis
                    + " type=" + error.getClass().getSimpleName()
                    + " message=" + concise(error));
            System.exit(1);
        }
    }

    private static String concise(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        if (msg == null || msg.isBlank()) msg = error.getMessage();
        if (msg == null) return "";
        String flat = msg.replaceAll("\\s+", " ").trim();
        return flat.length() <= 600 ? flat : flat.substring(0, 600) + "...";
    }
}

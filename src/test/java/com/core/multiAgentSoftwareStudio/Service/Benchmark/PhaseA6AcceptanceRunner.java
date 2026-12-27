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
 * V2 端到端验收、模型标定与高难能力边界压测入口（普通 main 方法，不会被 mvn test 自动执行）。
 * 用法：<log-root> <slot-name> <short|poll|blog|snake-ws|notes|snake|kanban> [coder-model-override] [planner-model-override]
 */
public final class PhaseA6AcceptanceRunner {
    private static final Map<String, String> BENCHMARK_CASES = Map.of(
            "short", "url-shortener-behavior-v1",
            "poll", "poll-system-behavior-v1",
            "blog", "blog-form-behavior-v1",
            "snake-ws", "snake-websocket-basic");
    private static final Map<String, String> FREE_PROMPTS = Map.of(
            "notes", "生成一个简易的便签和记事本程序，要包含前后端",
            "snake", "生成一个简易的贪吃蛇小游戏，要包含前后端",
            "kanban", """
                    请生成一个 Java 17、Spring Boot、Maven 的团队协作任务看板（Mini-Kanban）全栈 Web 应用，使用默认 8080 端口。
                    1. 数据模型与持久化：使用 Spring Data JPA + H2，显式配置 spring.datasource.url=jdbc:h2:file:./data/kanban（禁止使用 AUTO_SERVER=TRUE），保证重启后数据不丢失。
                       包含核心实体：User（用户名唯一、密码哈希、角色 ADMIN/MEMBER）、Project（名称、描述、创建者）、Task（所属项目、标题、描述、状态 TODO/IN_PROGRESS/REVIEW/DONE、优先级 LOW/MEDIUM/HIGH、指派人、截止日期、乐观锁 @Version）、TaskComment（任务评论）与 ActivityLog（任务状态流转与关键变更日志）。
                    2. 认证与权限：提供 POST /api/auth/register、POST /api/auth/login、GET /api/auth/me、POST /api/auth/logout（基于服务端 Session 或 Bearer Token 均可）。
                       未登录访问除认证接口外的 /api/** 返回 401；普通 MEMBER 尝试删除非自己创建的项目返回 403；启动时初始化演示管理员与成员账号以便直接体验。
                    3. 业务接口与并发控制：
                       - 项目管理：GET /api/projects、POST /api/projects、DELETE /api/projects/{id}
                       - 任务管理：GET /api/projects/{projectId}/tasks（支持 status/priority/assigneeId/keyword 组合筛选与 page/size 分页）、POST /api/projects/{projectId}/tasks、PUT /api/tasks/{id}、PATCH /api/tasks/{id}/status、DELETE /api/tasks/{id}
                       - 更新任务与流转状态需校验乐观锁 version，版本冲突返回 409 Conflict；非法输入返回 400，资源不存在返回 404。
                       - 协作记录：GET/POST /api/tasks/{id}/comments、GET /api/tasks/{id}/activities。
                    4. 完整前端页面：访问 / 进入完整可用的现代看板应用，支持登录/注册切换、项目切换与新建、四列状态看板（TODO/IN_PROGRESS/REVIEW/DONE）、按状态/优先级/关键词筛选、任务详情弹窗（编辑、状态流转、发表评论、查看操作日志）以及清晰的 401/403/409 错误提示。
                    5. 自动化测试：提供 JUnit 5 与 Spring Boot 集成测试，覆盖认证鉴权（401/403）、项目与任务 CRUD、组合筛选分页、乐观锁并发冲突（409）、评论与状态流转审计日志。
                    """);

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
            conditions.put("coderEnableThinking", aiProps.getCoder().getEnableThinking());
            conditions.put("plannerEnableThinking", aiProps.getPlanner().getEnableThinking());
            conditions.put("parallelToolCalls", aiProps.isParallelToolCalls());
            conditions.put("maxModelTurns", limits.getDevelopment().getMaxModelTurns());
            conditions.put("maxToolCalls", limits.getDevelopment().getMaxToolCalls());
            conditions.put("maxContextTokens", limits.getContext().getMaxContextTokens());
            conditions.put("maxWorkingContextTokens", limits.getContext().getMaxWorkingContextTokens());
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

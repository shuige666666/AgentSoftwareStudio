package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.FrontendCallContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ProjectContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ViewContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.FileBlueprint;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectStructure;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 在初次开发和上下文压缩后生成同一份紧凑、稳定的任务说明。 */
public final class DevelopmentMilestoneObjective {

    private DevelopmentMilestoneObjective() { }

    /** 提供完整目标信息，以紧凑 Markdown 替代冗余的 Java Record toString()。 */
    public static String projectContext(SoftwareStudioWorkflowData data) {
        StringBuilder out = new StringBuilder();
        out.append("Original user request:\n").append(safe(data.userRequest)).append("\n\n");
        if (data.prd != null) {
            appendPrd(out, data.prd);
        }
        if (data.structure != null) {
            appendStructure(out, data.structure);
        }
        if (data.contract != null) {
            appendContract(out, data.contract);
        }
        return out.toString();
    }

    /** 单任务也交付保存的失败证据；新验证完成后可移出旧诊断，避免续接只看到原始需求。 */
    public static String renderSingle(SoftwareStudioWorkflowData data, boolean includePreviousFailure) {
        String objective = projectContext(data) + """
                Implement and verify the complete requested project in the current workspace.

                Inspect the real workspace and its already compiling scaffold before editing. Keep the existing
                build configuration and application bootstrap unless a concrete business need requires a change.
                Create or update business code, frontend, meaningful behavior tests and README in this same session.
                Keep controller, service, persistence, DTO, template, JavaScript and CSS contracts consistent.
                Use bash for focused diagnosis; submit_checkpoint(scope=progress) for full build and all existing tests.
                Resolve failures in this session, then submit_checkpoint(scope=final) for completion.
                """;
        if (includePreviousFailure && data.milestoneState != null && !data.milestoneState.lastFailure().isBlank()) {
            objective += "\nPrevious interruption evidence; revalidate against current source:\n"
                    + data.milestoneState.lastFailure() + "\n";
        }
        return objective;
    }

    /** 根据持久化任务状态重建当前目标，避免压缩后沿用已经完成的任务。 */
    public static String render(SoftwareStudioWorkflowData data) {
        return render(data, true);
    }

    /** 已收到本会话验证时，历史中断诊断由当前权威反馈替代，完整目标仍保留。 */
    public static String render(SoftwareStudioWorkflowData data, boolean includePreviousFailure) {
        StringBuilder objective = new StringBuilder(projectContext(data)).append("""
                Implement and verify the complete project. Business milestones are advisory planning aids.
                Use one continuous development session and one global model/tool budget.
                You may combine tasks, change their implementation order, and implement shared code.
                Inspect source before editing and add meaningful behavior tests. Preserve required behavior.
                For diagnostic validation call submit_checkpoint(scope=progress) without milestone IDs.
                To request acceptance of implemented tasks, use milestoneId or milestoneIds (an array of IDs).
                Acceptance requires a passing checkpoint of the selected and already accepted contracts.
                Request submit_checkpoint(scope=final) whenever the whole project is ready, even if individual
                milestone acceptance records are missing. Final still requires the full contract, all tests,
                and bound independent public behavior checks. Never infer completion from a build alone.
                """).append("\n\nBusiness milestones:\n");
        data.milestoneState.tasks().forEach(task -> objective.append("- ").append(task.id())
                .append(": ").append(task.goal())
                .append(task.accepted() ? " [accepted at " + task.sourceHash() + "]" : " [pending]")
                .append(" criteria=").append(task.acceptanceCriteria())
                .append('\n'));
        objective.append("Use read_planning(slice-plan.json) for each task's contract mapping; the full project contract is above.\n");
        var current = data.milestoneState.current();
        if (current != null) {
            objective.append("\nSuggested next milestone: ").append(current.id()).append('\n');
            objective.append("Current acceptance criteria: ").append(current.acceptanceCriteria()).append('\n');
            data.sliceDeliveryPlan.slices().stream().filter(slice -> slice.id().equals(current.id()))
                    .findFirst().ifPresent(slice -> appendCurrentContract(objective, slice.contract(), data.contract));
        }
        if (includePreviousFailure && !data.milestoneState.lastFailure().isBlank()) {
            objective.append("Last failure: ").append(data.milestoneState.lastFailure()).append('\n');
        }
        return objective.toString();
    }

    /** 紧凑输出需求摘要，省略空列表标签。 */
    private static void appendPrd(StringBuilder out, PrdDocument prd) {
        out.append("## Product Requirements\n");
        if (!blank(prd.projectName())) out.append("Project: ").append(prd.projectName()).append('\n');
        if (!blank(prd.projectGoal())) out.append("Goal: ").append(prd.projectGoal()).append('\n');
        appendBulletList(out, "User stories", prd.userStories());
        if (!prd.techStack().isEmpty()) {
            out.append("Tech stack: ").append(String.join(", ", prd.techStack())).append('\n');
        }
        appendBulletList(out, "Business rules", prd.businessRules());
        appendBulletList(out, "Assumptions", prd.assumptions());
        appendBulletList(out, "Open questions", prd.openQuestions());
        out.append('\n');
    }

    /** 紧凑输出架构与文件蓝图，每文件一行，省略空依赖与冗余键名。 */
    private static void appendStructure(StringBuilder out, ProjectStructure structure) {
        out.append("## Architecture\n");
        out.append("Root package: ").append(safe(structure.rootPackage()))
                .append(" | Type: ").append(safe(structure.projectType()))
                .append(" | Main class: ").append(safe(structure.mainClassName()))
                .append('\n');
        for (FileBlueprint file : structure.files()) {
            if (file == null) continue;
            appendBlueprint(out, file);
        }
        out.append('\n');
    }

    /** 紧凑输出公开契约，保留全部字段语义和错误响应键值。 */
    private static void appendContract(StringBuilder out, ProjectContract contract) {
        boolean hasAny = !contract.endpoints().isEmpty() || !contract.views().isEmpty()
                || !contract.frontendCalls().isEmpty() || !contract.additionalFiles().isEmpty();
        if (!hasAny) return;
        out.append("## Public Contract\n");
        if (!contract.endpoints().isEmpty()) {
            out.append("Endpoints:\n");
            for (ApiEndpointContract endpoint : contract.endpoints()) {
                if (endpoint != null) out.append("- ").append(formatEndpoint(endpoint)).append('\n');
            }
        }
        if (!contract.views().isEmpty()) {
            out.append("Views:\n");
            for (ViewContract view : contract.views()) {
                if (view != null) out.append("- ").append(formatView(view)).append('\n');
            }
        }
        if (!contract.frontendCalls().isEmpty()) {
            out.append("Frontend calls:\n");
            for (FrontendCallContract call : contract.frontendCalls()) {
                if (call != null) out.append("- ").append(formatFrontendCall(call)).append('\n');
            }
        }
        if (!contract.additionalFiles().isEmpty()) {
            out.append("Additional files:\n");
            for (FileBlueprint file : contract.additionalFiles()) {
                if (file != null) appendBlueprint(out, file);
            }
        }
        out.append('\n');
    }

    private static void appendBlueprint(StringBuilder out, FileBlueprint file) {
        out.append("- ").append(file.targetPath()).append(" [").append(file.effectiveLayer()).append("]: ")
                .append(safe(file.functionalityDescription()));
        if (!file.keyMethods().isEmpty()) {
            out.append(" | methods: ").append(file.keyMethods());
        }
        if (!file.dependsOn().isEmpty()) {
            out.append(" | depends: ").append(file.dependsOn());
        }
        out.append('\n');
    }

    private static String formatEndpoint(ApiEndpointContract endpoint) {
        StringBuilder line = new StringBuilder();
        line.append(endpoint.method()).append(' ').append(endpoint.path());
        if (!blank(endpoint.implementedBy())) {
            line.append(" (by ").append(endpoint.implementedBy()).append(')');
        }
        if (!blank(endpoint.description())) {
            line.append(": ").append(endpoint.description());
        }
        if (!blank(endpoint.requestDto())) {
            line.append(" | req=").append(endpoint.requestDto());
        }
        if (!blank(endpoint.responseDto())) {
            line.append(" | resp=").append(endpoint.responseDto());
        }
        if (!endpoint.requestFields().isEmpty()) {
            line.append(" | reqFields=").append(formatMap(endpoint.requestFields()));
        }
        if (!endpoint.responseFields().isEmpty()) {
            line.append(" | respFields=").append(formatMap(endpoint.responseFields()));
        }
        if (!endpoint.errorResponses().isEmpty()) {
            line.append(" | errors=").append(formatMap(endpoint.errorResponses()));
        }
        if (!endpoint.behaviorIds().isEmpty()) {
            line.append(" | behaviors=").append(endpoint.behaviorIds());
        }
        return line.toString();
    }

    private static String formatView(ViewContract view) {
        StringBuilder line = new StringBuilder();
        line.append(view.name()).append(" -> ").append(view.templatePath());
        if (!blank(view.returnedBy())) {
            line.append(" (by ").append(view.returnedBy()).append(')');
        }
        if (!blank(view.description())) {
            line.append(": ").append(view.description());
        }
        return line.toString();
    }

    private static String formatFrontendCall(FrontendCallContract call) {
        StringBuilder line = new StringBuilder();
        line.append(call.sourceFile()).append(": ").append(call.method()).append(' ').append(call.path());
        if (!blank(call.description())) {
            line.append(" (").append(call.description()).append(')');
        }
        return line.toString();
    }

    private static String formatMap(Map<String, String> values) {
        return values.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(", ", "{", "}"));
    }

    private static void appendBulletList(StringBuilder out, String heading, List<String> items) {
        if (items == null || items.isEmpty()) return;
        out.append(heading).append(":\n");
        for (String item : items) {
            if (!blank(item)) out.append("- ").append(item).append('\n');
        }
    }

    /** 总契约已提供相同细节时只列当前范围；任务独有约定仍紧凑展开，不能因去重丢失规则。 */
    private static void appendCurrentContract(StringBuilder objective,
            ProjectContract current,
            ProjectContract full) {
        objective.append("Current milestone contract (matching details are in the full contract above):\n");
        if (full == null || current == null) {
            if (current != null) appendContract(objective, current);
            return;
        }
        current.endpoints().forEach(endpoint -> objective.append("- endpoint: ")
                .append(full.endpoints().contains(endpoint)
                        ? endpoint.method() + " " + endpoint.path()
                        : formatEndpoint(endpoint))
                .append('\n'));
        current.views().forEach(view -> objective.append("- view: ")
                .append(full.views().contains(view)
                        ? view.name() + " -> " + view.templatePath()
                        : formatView(view))
                .append('\n'));
        current.frontendCalls().forEach(call -> objective.append("- frontend call: ")
                .append(full.frontendCalls().contains(call)
                        ? call.sourceFile() + " " + call.method() + " " + call.path()
                        : formatFrontendCall(call))
                .append('\n'));
        current.additionalFiles().forEach(file -> {
            if (full.additionalFiles().contains(file)) {
                objective.append("- file: ").append(file.targetPath()).append('\n');
            } else {
                appendBlueprint(objective, file);
            }
        });
    }

    private static String safe(String value) { return value == null ? "" : value; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}

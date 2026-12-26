package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;

import java.util.List;
import java.util.Map;

/**
 * 渲染紧凑、字节稳定的 Markdown 项目规格（作为开发会话固定消息 [1]，保护远程 Prompt KV 缓存）。
 */
public final class ProjectSpecFormatter {

    private ProjectSpecFormatter() { }

    public static String render(SoftwareStudioWorkflowData data) {
        StringBuilder out = new StringBuilder();
        out.append("# Project Specification\n\n");
        out.append("## User Request\n")
                .append(safe(data == null ? "" : data.userRequest)).append("\n\n");

        if (data != null && data.prd != null) {
            out.append("## Product Summary\n");
            out.append("- Project: ").append(safe(data.prd.projectName())).append('\n');
            out.append("- Goal: ").append(safe(data.prd.projectGoal())).append('\n');
            appendList(out, "Required Behaviors", data.prd.userStories());
            appendList(out, "Business Rules", data.prd.businessRules());
            appendList(out, "Tech Stack", data.prd.techStack());
            appendList(out, "Assumptions", data.prd.assumptions());
            out.append('\n');
        }

        if (data != null && data.planningDesign != null) {
            var d = data.planningDesign;
            out.append("## Architecture & Coordinates\n");
            out.append("- Project Type: `").append(safe(d.projectType())).append("`\n");
            out.append("- Root Package: `").append(safe(d.rootPackage())).append("` (ALL main Java classes MUST live under this package)\n");
            out.append("- Main Class: `").append(safe(d.mainClassName())).append("`\n");
            if (data.scaffoldSpec != null && !data.scaffoldSpec.baseDependencies().isEmpty()) {
                out.append("- Pre-installed Maven Dependencies: ")
                        .append(String.join(", ", data.scaffoldSpec.baseDependencies())).append('\n');
            } else if (!d.dependencies().isEmpty()) {
                out.append("- Planned Dependencies: ").append(String.join(", ", d.dependencies())).append('\n');
            }
            if (!d.domainDesign().isBlank()) {
                out.append("\n### Domain & Persistence Design\n").append(d.domainDesign()).append('\n');
            }
            if (!d.endpoints().isEmpty()) {
                out.append("\n### Public API Contract\n");
                for (ApiEndpointContract ep : d.endpoints()) {
                    if (ep == null) continue;
                    out.append("- **").append(safe(ep.method())).append(' ').append(safe(ep.path())).append("**");
                    if (!ep.description().isBlank()) out.append(" — ").append(ep.description());
                    if (!ep.requestFields().isEmpty()) out.append(" | req: ").append(formatMap(ep.requestFields()));
                    if (!ep.responseFields().isEmpty()) out.append(" | res: ").append(formatMap(ep.responseFields()));
                    if (!ep.errorResponses().isEmpty()) out.append(" | err: ").append(formatMap(ep.errorResponses()));
                    if (!ep.behaviorIds().isEmpty()) out.append(" | behaviors: ").append(String.join(",", ep.behaviorIds()));
                    out.append('\n');
                }
            }
            if (!d.pages().isEmpty()) {
                out.append("\n### Pages & UI\n");
                for (PageContract page : d.pages()) {
                    if (page == null) continue;
                    out.append("- `").append(page.path()).append("` [").append(page.type()).append("]: ")
                            .append(page.description()).append('\n');
                }
            }
            if (!d.behaviorCoverage().isEmpty()) {
                out.append("\n### Behavior Coverage\n");
                d.behaviorCoverage().forEach((id, refs) ->
                        out.append("- ").append(id).append(": ").append(String.join(", ", refs)).append('\n'));
            }
            out.append('\n');
        }

        out.append("## Delivery Checklist\n")
                .append("1. Implement all backend APIs, domain logic, persistence, and frontend pages/assets under `rootPackage` and `src/main/resources/`.\n")
                .append("2. Write meaningful JUnit/MockMvc/SpringBootTest business tests covering core flows and 400/404 edge cases.\n")
                .append("3. Write project-root `README.md` with accurate build/run/test commands (use `mvn`, not `./mvnw` unless wrapper files exist).\n")
                .append("4. Call `finish` to run authoritative isolated build, test, and runtime startup verification.\n");

        if (data != null && data.lastVerificationFailure != null && !data.lastVerificationFailure.isBlank()) {
            out.append("\n## Previous Unresolved Verification Failure (Resume Context)\n")
                    .append(data.lastVerificationFailure.trim()).append('\n');
        }
        return out.toString();
    }

    private static void appendList(StringBuilder out, String title, List<String> items) {
        if (items == null || items.isEmpty()) return;
        out.append("\n### ").append(title).append('\n');
        for (String item : items) {
            if (item != null && !item.isBlank()) {
                out.append("- ").append(item.trim()).append('\n');
            }
        }
    }

    private static String formatMap(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        map.forEach((k, v) -> {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(k).append('=').append(v);
        });
        return sb.toString();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}

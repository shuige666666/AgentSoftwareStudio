package com.core.multiAgentSoftwareStudio.Model.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ProjectContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ViewContract;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * V2 精简规划设计：仅定义工程坐标、依赖、领域设计、对外 API 与页面契约，不再预猜所有内部类蓝图。
 */
public record PlanningDesign(
        String projectType,
        String rootPackage,
        String mainClassName,
        List<String> dependencies,
        String domainDesign,
        List<ApiEndpointContract> endpoints,
        List<PageContract> pages,
        Map<String, List<String>> behaviorCoverage
) implements Serializable {
    private static final long serialVersionUID = 1L;

    public PlanningDesign {
        projectType = projectType == null || projectType.isBlank() ? "SPRING_BOOT" : projectType.trim();
        rootPackage = rootPackage == null ? "" : rootPackage.trim();
        mainClassName = mainClassName == null ? "" : mainClassName.trim();
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        domainDesign = domainDesign == null ? "" : domainDesign.trim();
        endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        pages = pages == null ? List.of() : List.copyOf(pages);
        behaviorCoverage = behaviorCoverage == null ? Map.of() : Map.copyOf(behaviorCoverage);
    }

    public ProjectStructure toProjectStructure() {
        return new ProjectStructure(rootPackage, projectType, mainClassName, List.of());
    }

    public ProjectContract toProjectContract() {
        List<ViewContract> views = pages.stream()
                .filter(PageContract::isThymeleaf)
                .map(p -> {
                    String name = p.path().replaceAll("^/+|/+$", "");
                    if (name.isBlank()) name = "index";
                    return new ViewContract(name, "src/main/resources/templates/" + name + ".html", "", p.description());
                })
                .toList();
        return new ProjectContract(endpoints, views, List.of(), List.of());
    }
}

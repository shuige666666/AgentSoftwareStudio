package com.core.multiAgentSoftwareStudio.Model.Generation;

import java.io.Serializable;
import java.util.List;

/**
 * 平台在业务编码前渲染的固定工程骨架规格。
 */
public record ProjectScaffoldSpec(
        String projectName,
        String rootPackage,
        String mainClassName,
        String projectType,
        List<String> baseDependencies
) implements Serializable {
    private static final long serialVersionUID = 2L;

    public ProjectScaffoldSpec {
        projectType = projectType == null || projectType.isBlank() ? "SPRING_BOOT" : projectType;
        baseDependencies = baseDependencies == null ? List.of() : List.copyOf(baseDependencies);
    }
}

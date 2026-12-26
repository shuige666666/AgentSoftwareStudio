package com.core.multiAgentSoftwareStudio.Model.Generation.Contract;

import java.io.Serializable;

/**
 * 规划声明的页面入口契约（静态 HTML 或 Thymeleaf 视图）。
 */
public record PageContract(
        String path,
        String type,
        String description
) implements Serializable {
    private static final long serialVersionUID = 1L;

    public PageContract {
        path = path == null || path.isBlank() ? "/" : path.trim();
        type = type == null || type.isBlank() ? "STATIC_HTML" : type.trim().toUpperCase();
        description = description == null ? "" : description.trim();
    }

    public boolean isThymeleaf() {
        return "THYMELEAF".equalsIgnoreCase(type);
    }
}

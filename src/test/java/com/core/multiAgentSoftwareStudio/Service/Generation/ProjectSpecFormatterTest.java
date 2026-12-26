package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectSpecFormatterTest {

    @Test
    void rendersCompactStableMarkdownWithCoordinatesContractsAndResumeFailure() {
        SoftwareStudioWorkflowData data = new SoftwareStudioWorkflowData("生成一个简易便签系统");
        data.prd = new PrdDocument("简易便签", "管理便签",
                List.of("B1: 创建便签", "B2: 删除便签"),
                List.of("Java 17", "Spring Boot 3.2.4", "H2"),
                List.of("标题不能为空"), List.of("使用 H2 文件库"), List.of());
        data.planningDesign = new PlanningDesign(
                "SPRING_BOOT", "com.example.notes", "com.example.notes.NotesApplication",
                List.of("web", "validation", "jpa", "h2"),
                "Note entity persisted in H2 file DB.",
                List.of(new ApiEndpointContract("POST", "/api/notes", "", "", "", "create note",
                        Map.of("title", "string"), Map.of("id", "long"), Map.of("400", "blank title"), List.of("B1"))),
                List.of(new PageContract("/", "STATIC_HTML", "Notes single page UI")),
                Map.of("B1", List.of("POST /api/notes", "GET /")));
        data.lastVerificationFailure = "Surefire failed: NoteControllerTest.rejectsBlankTitle";

        String spec = ProjectSpecFormatter.render(data);

        assertTrue(spec.contains("# Project Specification"));
        assertTrue(spec.contains("`com.example.notes`"));
        assertTrue(spec.contains("**POST /api/notes**"));
        assertTrue(spec.contains("`/` [STATIC_HTML]"));
        assertTrue(spec.contains("NoteControllerTest.rejectsBlankTitle"));
        assertTrue(spec.contains("Call `finish`"));
        assertFalse(spec.contains("ApiEndpointContract["), "Must not dump raw Java Record toString()");
        assertTrue(spec.length() < 2_500);
    }
}

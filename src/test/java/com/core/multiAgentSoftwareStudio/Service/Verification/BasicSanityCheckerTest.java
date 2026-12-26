package com.core.multiAgentSoftwareStudio.Service.Verification;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicSanityCheckerTest {
    @TempDir Path root;

    private final BasicSanityChecker checker = new BasicSanityChecker();

    @Test
    void zeroFalsePositivesForWrappedFrontendApiHelperFunctions() throws Exception {
        Files.writeString(root.resolve("README.md"), "# Notes\nRun: `mvn spring-boot:run`\nTest: `mvn test`\n",
                StandardCharsets.UTF_8);
        PlanningDesign design = new PlanningDesign(
                "SPRING_BOOT", "com.example.notes", "com.example.notes.NotesApplication",
                List.of("web", "jpa", "h2"), "Notes app",
                List.of(new ApiEndpointContract("POST", "/api/notes", "", "", "", "create")),
                List.of(new PageContract("/", "STATIC_HTML", "Notes UI")),
                Map.of("B1", List.of("POST /api/notes")));
        List<SourceCode> codes = List.of(
                new SourceCode("src/main/java/com/example/notes/NotesApplication.java", "java",
                        "package com.example.notes;\npublic class NotesApplication {}"),
                new SourceCode("src/main/java/com/example/notes/controller/NoteController.java", "java",
                        "package com.example.notes.controller;\npublic class NoteController {}"),
                new SourceCode("src/main/resources/static/index.html", "html", "<html><body>Notes</body></html>"),
                // 历史 72 轮便签的真实前端封装风格：曾触发旧 ContractValidationService 7 条误报，V2 必须 0 误报
                new SourceCode("src/main/resources/static/app.js", "js",
                        "async function apiRequest(method, path, body) { return fetch(path, { method, body }); }\n"
                                + "apiRequest('POST', '/api/notes', JSON.stringify({title:'hi'}));\n"));

        var result = checker.evaluate(root, codes, design);

        assertTrue(result.evaluated());
        assertTrue(result.passed(), "Expected zero false positives: " + result.findings());
    }

    @Test
    void blocksPackageRootMismatchPlaceholderMissingPageAndFakeWrapper() throws Exception {
        Files.writeString(root.resolve("README.md"), "# Notes\nRun `./mvnw test`\n", StandardCharsets.UTF_8);
        PlanningDesign design = new PlanningDesign(
                "SPRING_BOOT", "com.example.notes", "com.example.notes.NotesApplication",
                List.of("web"), "Notes", List.of(),
                List.of(new PageContract("/", "STATIC_HTML", "Home")), Map.of());
        List<SourceCode> codes = List.of(
                new SourceCode("src/main/java/com/example/note/NoteController.java", "java",
                        "package com.example.note;\n// TODO: implement\npublic class NoteController {}"));

        var result = checker.evaluate(root, codes, design);

        assertFalse(result.passed());
        List<String> gates = result.blockingFindings().stream().map(f -> f.gate()).toList();
        assertTrue(gates.contains("PACKAGE_ROOT"), "Should catch package mismatch: " + gates);
        assertTrue(gates.contains("NO_PLACEHOLDER_SOURCE"), "Should catch placeholder: " + gates);
        assertTrue(gates.contains("DECLARED_PAGES"), "Should catch missing HTML page: " + gates);
        assertTrue(gates.contains("README_DELIVERY"), "Should catch missing ./mvnw wrapper: " + gates);
    }
}

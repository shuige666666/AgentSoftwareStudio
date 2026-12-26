package com.core.multiAgentSoftwareStudio.Service.Verification;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectQualityPolicyResult;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityGateSeverity;
import com.core.multiAgentSoftwareStudio.Model.Generation.QualityPolicyFinding;
import com.core.multiAgentSoftwareStudio.Model.Generation.SourceCode;
import com.core.multiAgentSoftwareStudio.Model.Workflow.FailureKind;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V2 零误报轻量基础自检（取代 1,750 行脆弱正则静态解析器）：
 * 仅校验确定性硬事实：无占位符源码、主源码严格归属 rootPackage、声明的页面资源落盘、真实非空 README。
 * 绝不用正则猜测前端 JS fetch/封装函数写法。
 */
@Service
public class BasicSanityChecker {
    private static final Pattern INVALID_PACKAGE_PLACEHOLDER = Pattern.compile("(?m)^\\s*package\\s+\\.\\.\\.\\s*;");
    private static final Pattern PACKAGE_DECL = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_$][\\w$.]*)\\s*;");
    private static final Pattern WRAPPER_CMD = Pattern.compile(
            "(?m)(?:^\\s*(?:[$>]\\s*)?|`)((?:\\./|\\.\\\\)?mvnw(?:\\.cmd|\\.bat)?)(?=\\s)");

    public ProjectQualityPolicyResult evaluate(Path sourceRoot,
                                               List<SourceCode> codes,
                                               PlanningDesign design) {
        List<QualityPolicyFinding> findings = new ArrayList<>();
        List<SourceCode> safeCodes = codes == null ? List.of() : codes;

        checkPlaceholders(safeCodes, findings);
        if (design != null && design.rootPackage() != null && !design.rootPackage().isBlank()) {
            checkPackageRoot(safeCodes, design.rootPackage().trim(), findings);
        }
        if (design != null && !design.pages().isEmpty()) {
            checkDeclaredPages(safeCodes, design.pages(), findings);
        }
        checkReadmeDelivery(sourceRoot, findings);

        boolean passed = findings.stream().noneMatch(f -> f.severity() == QualityGateSeverity.BLOCK);
        return new ProjectQualityPolicyResult(passed, List.copyOf(findings), List.of(), true);
    }

    private void checkPlaceholders(List<SourceCode> codes, List<QualityPolicyFinding> findings) {
        for (SourceCode code : codes) {
            if (code == null || code.filename() == null) continue;
            String content = code.code() == null ? "" : code.code();
            String lower = content.toLowerCase(Locale.ROOT);
            if (INVALID_PACKAGE_PLACEHOLDER.matcher(content).find()
                    || lower.contains("todo: implement")
                    || lower.contains("placeholder implementation")) {
                findings.add(new QualityPolicyFinding(
                        "NO_PLACEHOLDER_SOURCE",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "Placeholder code detected in " + normalize(code.filename())));
            }
        }
    }

    private void checkPackageRoot(List<SourceCode> codes, String rootPackage, List<QualityPolicyFinding> findings) {
        String expectedPrefix = "src/main/java/" + rootPackage.replace('.', '/') + "/";
        for (SourceCode code : codes) {
            if (code == null || code.filename() == null) continue;
            String path = normalize(code.filename());
            if (!path.startsWith("src/main/java/") || !path.endsWith(".java")) {
                continue;
            }
            if (!path.startsWith(expectedPrefix)) {
                findings.add(new QualityPolicyFinding(
                        "PACKAGE_ROOT",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "Main Java source " + path + " is outside rootPackage " + rootPackage
                                + " (expected under " + expectedPrefix + "); Spring Boot component scan will miss it."));
                continue;
            }
            Matcher matcher = PACKAGE_DECL.matcher(code.code() == null ? "" : code.code());
            if (matcher.find()) {
                String declared = matcher.group(1);
                if (!declared.equals(rootPackage) && !declared.startsWith(rootPackage + ".")) {
                    findings.add(new QualityPolicyFinding(
                            "PACKAGE_ROOT",
                            QualityGateSeverity.BLOCK,
                            FailureKind.CONTRACT,
                            "Main Java source " + path + " declares package " + declared
                                    + " which is outside rootPackage " + rootPackage + "."));
                }
            }
        }
    }

    private void checkDeclaredPages(List<SourceCode> codes,
                                    List<PageContract> pages,
                                    List<QualityPolicyFinding> findings) {
        boolean expectsStaticHtml = pages.stream().anyMatch(p -> p != null && !p.isThymeleaf());
        boolean expectsThymeleaf = pages.stream().anyMatch(p -> p != null && p.isThymeleaf());

        boolean hasStaticHtml = codes.stream().filter(c -> c != null && c.filename() != null)
                .map(c -> normalize(c.filename()).toLowerCase(Locale.ROOT))
                .anyMatch(p -> p.startsWith("src/main/resources/static/") && p.endsWith(".html"));
        boolean hasTemplateHtml = codes.stream().filter(c -> c != null && c.filename() != null)
                .map(c -> normalize(c.filename()).toLowerCase(Locale.ROOT))
                .anyMatch(p -> p.startsWith("src/main/resources/templates/") && p.endsWith(".html"));

        if (expectsStaticHtml && !hasStaticHtml && !hasTemplateHtml) {
            findings.add(new QualityPolicyFinding(
                    "DECLARED_PAGES",
                    QualityGateSeverity.BLOCK,
                    FailureKind.CONTRACT,
                    "Design declares a frontend page but no HTML file exists under src/main/resources/static/ or templates/."));
        }
        if (expectsThymeleaf && !hasTemplateHtml) {
            findings.add(new QualityPolicyFinding(
                    "DECLARED_PAGES",
                    QualityGateSeverity.BLOCK,
                    FailureKind.CONTRACT,
                    "Design declares THYMELEAF page(s) but no template HTML exists under src/main/resources/templates/."));
        }
    }

    private void checkReadmeDelivery(Path sourceRoot, List<QualityPolicyFinding> findings) {
        if (sourceRoot == null) return;
        Path readme = sourceRoot.resolve("README.md");
        String text = "";
        if (Files.isRegularFile(readme)) {
            try {
                text = Files.readString(readme, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                text = "";
            }
        }
        if (text.isBlank()) {
            findings.add(new QualityPolicyFinding(
                    "README_DELIVERY",
                    QualityGateSeverity.BLOCK,
                    FailureKind.CONTRACT,
                    "Project-root README.md is missing or blank. Add README.md with actual build/run/test commands and core usage steps."));
            return;
        }
        Matcher commands = WRAPPER_CMD.matcher(text);
        while (commands.find()) {
            String command = commands.group(1);
            String script = command.replaceFirst("^\\.[/\\\\]", "");
            if (!Files.isRegularFile(sourceRoot.resolve(script))
                    || !Files.isRegularFile(sourceRoot.resolve(".mvn/wrapper/maven-wrapper.properties"))) {
                findings.add(new QualityPolicyFinding(
                        "README_DELIVERY",
                        QualityGateSeverity.BLOCK,
                        FailureKind.CONTRACT,
                        "README.md invokes " + command
                                + " but the Maven wrapper script or .mvn/wrapper/maven-wrapper.properties is missing. Use `mvn` instead."));
                break;
            }
        }
    }

    private static String normalize(String path) {
        return path == null ? "" : path.replace('\\', '/').replaceFirst("^\\./", "");
    }
}

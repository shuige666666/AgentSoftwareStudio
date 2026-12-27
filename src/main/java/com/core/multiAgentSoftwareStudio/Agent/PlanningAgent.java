package com.core.multiAgentSoftwareStudio.Agent;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.PageContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.PlanningDesign;
import com.core.multiAgentSoftwareStudio.Model.Generation.PrdDocument;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatLanguageModel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V2 精简两步规划代理：需求摘要 -> 架构坐标与对外契约（不再预猜所有内部类文件蓝图）。
 */
public class PlanningAgent extends AbstractJsonAgent {
    private static final Pattern VALID_PACKAGE = Pattern.compile("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*");
    private static final Pattern EXPLICIT_HTTP = Pattern.compile("(?i)\\b(GET|POST|PUT|PATCH|DELETE)\\s+(/[^\\s，。；,;)]*)");

    private static final String REQUIREMENT_PROMPT = """
            You are the planning agent for a Java 17 / Spring Boot project generator.
            Preserve every explicitly requested user-visible feature and technical restriction; do not drop features.
            Return one JSON object with exactly these top-level fields:
            {
              "projectName": "...",
              "projectGoal": "...",
              "userStories": ["B1: user can ...", "B2: user can ..."],
              "techStack": ["Java 17", "Spring Boot 3.2.4", "..."],
              "businessRules": ["..."],
              "assumptions": ["..."],
              "openQuestions": []
            }
            Give each required behavior a stable unique B1, B2, ... prefix. Keep it concise and factual.
            Keep techStack strictly to Java 17, Spring Boot 3.2.4 starters (web, validation, jpa, h2, thymeleaf, websocket, security, test / JUnit 5 / AssertJ / MockMvc / Jackson), and vanilla HTML/CSS/JS.
            Do NOT invent extra third-party Maven libraries (such as json-schema-validator, awaitility, lombok, guava) unless explicitly requested by the user.
            """;

    private static final String DESIGN_PROMPT = """
            You are the same planning agent. Produce a CONCISE architecture and public contract JSON.
            Do NOT invent internal Java/JS class lists; the coding agent will organize internal files cleanly under rootPackage.
            Use Java 17 and Spring Boot 3.2.4 for Spring Boot web/REST projects.
            Return one JSON object with this exact shape:
            {
              "projectType": "SPRING_BOOT",
              "rootPackage": "com.example.app",
              "mainClassName": "com.example.app.Application",
              "dependencies": ["web", "validation", "jpa", "h2"],
              "domainDesign": "Concise summary of domain entities, state transitions, persistence choice, and error rules.",
              "endpoints": [
                {
                  "method": "POST",
                  "path": "/api/items",
                  "description": "Create an item",
                  "requestFields": {"title": "string, required"},
                  "responseFields": {"id": "long", "title": "string"},
                  "errorResponses": {"400": "blank title", "404": "not found"},
                  "behaviorIds": ["B1"]
                }
              ],
              "pages": [
                {
                  "path": "/",
                  "type": "STATIC_HTML",
                  "description": "Single-page frontend interacting with the API"
                }
              ],
              "behaviorCoverage": {"B1": ["POST /api/items", "GET /"]}
            }
            Rules:
            - mainClassName MUST live directly inside rootPackage (e.g. rootPackage + ".Application").
            - dependencies should include only needed starters from: web, validation, jpa, h2, thymeleaf, websocket, security.
            - Do NOT require extra third-party Maven libraries in domainDesign unless explicitly requested by the user; rely on standard JDK 17, Spring Boot starters, Jackson, and JUnit 5/MockMvc/RestTemplate.
            - Preserve EVERY HTTP method and path explicitly mentioned in the original user request.
            - pages[].type must be STATIC_HTML (for src/main/resources/static/) or THYMELEAF (for templates/).
            - behaviorCoverage must map every B1, B2, ... story to at least one endpoint or page interaction.
            """;

    public PlanningAgent(ChatLanguageModel model, JsonPromptExecutor promptExecutor, ObjectMapper objectMapper) {
        super(model, promptExecutor, objectMapper);
    }

    public PrdDocument summarizeRequirements(String originalRequest) {
        PrdDocument first = askJson(REQUIREMENT_PROMPT, originalRequest, PrdDocument.class);
        List<String> missing = requirementProblems(first);
        if (missing.isEmpty()) {
            return first;
        }
        PrdDocument repaired = askJson(REQUIREMENT_PROMPT,
                "Original request:\n" + originalRequest + "\nPrevious summary:\n" + json(first)
                        + "\nRepair only these omissions:\n" + missing,
                PrdDocument.class);
        List<String> remaining = requirementProblems(repaired);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException("Planning requirement fields missing: " + remaining);
        }
        return repaired;
    }

    public PlanningDesign design(String originalRequest, PrdDocument requirements) {
        String input = "Original request:\n" + originalRequest + "\nRequirement summary:\n" + json(requirements);
        PlanningDesign first = normalize(askJson(DESIGN_PROMPT, input, PlanningDesign.class));
        List<String> problems = designProblems(first, requirements, originalRequest);
        if (problems.isEmpty()) {
            return first;
        }
        PlanningDesign repaired = normalize(askJson(DESIGN_PROMPT,
                input + "\nPrevious design:\n" + json(first)
                        + "\nRepair only these design issues:\n" + problems,
                PlanningDesign.class));
        List<String> remaining = designProblems(repaired, requirements, originalRequest);
        if (!remaining.isEmpty()) {
            throw new IllegalStateException("Planning design validation failed: " + remaining);
        }
        return repaired;
    }

    static List<String> requirementProblems(PrdDocument prd) {
        List<String> missing = new ArrayList<>();
        if (prd == null || blank(prd.projectName())) missing.add("projectName");
        if (prd == null || blank(prd.projectGoal())) missing.add("projectGoal");
        if (prd == null || prd.userStories().isEmpty()) {
            missing.add("userStories");
        } else {
            Set<String> ids = new HashSet<>();
            for (String story : prd.userStories()) {
                String id = behaviorId(story);
                if (id == null || !ids.add(id)) {
                    missing.add("unique B-numbered userStories");
                    break;
                }
            }
        }
        return missing;
    }

    static List<String> designProblems(PlanningDesign design, PrdDocument requirements, String originalRequest) {
        List<String> issues = new ArrayList<>();
        if (design == null) return List.of("design");
        if (blank(design.rootPackage()) || !VALID_PACKAGE.matcher(design.rootPackage()).matches()) {
            issues.add("valid rootPackage");
        }
        if (blank(design.mainClassName())) {
            issues.add("mainClassName");
        } else if (!blank(design.rootPackage())
                && !design.mainClassName().startsWith(design.rootPackage() + ".")) {
            issues.add("mainClassName must reside inside rootPackage (" + design.rootPackage() + ")");
        }
        if (design.endpoints().isEmpty() && design.pages().isEmpty()) {
            issues.add("at least one public endpoint or page");
        }
        for (ApiEndpointContract ep : design.endpoints()) {
            if (ep == null || blank(ep.method()) || blank(ep.path())) {
                issues.add("endpoints.method/path");
                break;
            }
        }
        if (blank(design.domainDesign())) {
            issues.add("domainDesign");
        }
        if (requirements != null) {
            for (String story : requirements.userStories()) {
                String id = behaviorId(story);
                if (id != null && (design.behaviorCoverage().get(id) == null
                        || design.behaviorCoverage().get(id).isEmpty())) {
                    issues.add("behaviorCoverage." + id);
                }
            }
        }
        if (originalRequest != null && !originalRequest.isBlank()) {
            Matcher m = EXPLICIT_HTTP.matcher(originalRequest);
            while (m.find()) {
                String method = m.group(1).toUpperCase();
                String path = m.group(2);
                boolean preserved = design.endpoints().stream()
                        .anyMatch(ep -> ep != null
                                && method.equalsIgnoreCase(ep.method())
                                && path.equals(ep.path()));
                if (!preserved) {
                    issues.add("missing user-specified endpoint " + method + " " + path);
                }
            }
        }
        return issues;
    }

    private PlanningDesign normalize(PlanningDesign design) {
        if (design == null) return null;
        String pkg = design.rootPackage();
        String main = design.mainClassName();
        if (!blank(pkg)) {
            if (blank(main)) {
                main = pkg + ".Application";
            } else if (!main.contains(".")) {
                main = pkg + "." + main;
            }
        }
        List<PageContract> pages = design.pages() == null ? List.of() : design.pages();
        return new PlanningDesign(
                blank(design.projectType()) ? "SPRING_BOOT" : design.projectType(),
                pkg,
                main,
                design.dependencies(),
                design.domainDesign(),
                design.endpoints(),
                pages,
                design.behaviorCoverage());
    }

    private static String behaviorId(String story) {
        if (story == null) return null;
        Matcher matcher = Pattern.compile("^\\s*(B\\d+)\\b").matcher(story);
        return matcher.find() ? matcher.group(1) : null;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

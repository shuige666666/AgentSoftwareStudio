package com.core.multiAgentSoftwareStudio.Service.Generation;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.*;
import com.core.multiAgentSoftwareStudio.Model.Generation.*;
import com.core.multiAgentSoftwareStudio.Model.Workflow.*;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DevelopmentMilestoneObjectiveTest {
    /** 单任务的旧中断证据与当前验证分开，移出旧诊断后完整交付要求仍保留。 */
    @Test
    void singleTaskFailureCanBeSupersededByCurrentVerification() {
        var empty = new ProjectContract(List.of(), List.of(), List.of(), List.of());
        var data = data(empty, empty);
        assertTrue(DevelopmentMilestoneObjective.renderSingle(data, true).contains("old-stop-diagnostic"));
        String current = DevelopmentMilestoneObjective.renderSingle(data, false);
        assertFalse(current.contains("old-stop-diagnostic"));
        assertTrue(current.contains("requested-capability"));
        assertTrue(current.contains("meaningful behavior tests and README"));
    }
    /** 同一约定只展开一次，公开错误响应、未来能力和当前任务独有规则仍完整可见。 */
    @Test
    void deduplicatesOnlyEqualContractEntriesAndKeepsUniqueSliceRules() {
        var shared = new ApiEndpointContract("POST", "/items", "Input", "Output", "Controller.create",
                "shared-create-rule", Map.of("name", "required"), Map.of("id", "generated"), Map.of("400", "invalid"), List.of("create"));
        var future = new ApiEndpointContract("DELETE", "/items/{id}", "", "", "Controller.delete", "future-delete-rule");
        var unique = new ApiEndpointContract("GET", "/items/summary", "", "", "Controller.summary", "slice-unique-rule");
        var full = new ProjectContract(List.of(shared, future), List.of(), List.of(), List.of());
        var current = new ProjectContract(List.of(shared, unique), List.of(), List.of(), List.of());
        var data = data(full, current);

        String goal = DevelopmentMilestoneObjective.render(data);

        assertEquals(1, goal.split("shared-create-rule", -1).length - 1);
        assertTrue(goal.contains("400=invalid"));
        assertTrue(goal.contains("name=required"));
        assertTrue(goal.contains("future-delete-rule"));
        assertTrue(goal.contains("slice-unique-rule"));
        assertTrue(goal.contains("endpoint: POST /items"));
        assertTrue(goal.startsWith(DevelopmentMilestoneObjective.projectContext(data)));
    }

    /** 初次续接保留历史原因；收到当前验证后可省去旧诊断，而不省去原始需求或验收条件。 */
    @Test
    void canReplacePreviousFailureWithoutRemovingTheTaskGoal() {
        var empty = new ProjectContract(List.of(), List.of(), List.of(), List.of());
        var data = data(empty, empty);
        assertTrue(DevelopmentMilestoneObjective.render(data).contains("old-stop-diagnostic"));
        String goal = DevelopmentMilestoneObjective.render(data, false);
        assertFalse(goal.contains("old-stop-diagnostic"));
        assertTrue(goal.contains("Original user request:\nrequested-capability"));
        assertTrue(goal.contains("task-criterion"));
        assertTrue(goal.contains("Suggested next milestone: task"));
    }

    /** 真实规模规划使用紧凑 Markdown 替代 Java Record toString()，体积明显下降且保留全部语义。 */
    @Test
    void rendersCompactMarkdownWithoutRecordToStringAndShrinksContext() {
        var data = new SoftwareStudioWorkflowData("生成一个简易前后端贪吃蛇小游戏");
        data.prd = new PrdDocument("简易贪吃蛇", "浏览器游玩贪吃蛇并提交排行榜",
                List.of("B1: 打开首页并开始游戏", "B2: 提交分数并查询排行榜"),
                List.of("Java 17", "Spring Boot 3.2.4", "H2"),
                List.of("昵称非空且分数非负"), List.of(), List.of());
        List<FileBlueprint> files = new java.util.ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            files.add(new FileBlueprint("Component" + i + ".java",
                    "src/main/java/com/example/snake/service/Component" + i + ".java",
                    "service", "snake-gameplay", "负责贪吃蛇第 " + i + " 项业务能力与状态校验",
                    List.of(), List.of()));
        }
        data.structure = new ProjectStructure("com.example.snake", "SPRING_BOOT",
                "com.example.snake.SnakeGameApplication", files);
        data.contract = new ProjectContract(List.of(
                new ApiEndpointContract("POST", "/api/game/start", "none", "StartGameResponse",
                        "GameController", "开始新游戏", Map.of(),
                        Map.of("rows", "int", "cols", "int", "score", "int"),
                        Map.of("500", "init failed"), List.of("B1")),
                new ApiEndpointContract("POST", "/api/scores", "SubmitScoreRequest", "SubmitScoreResponse",
                        "ScoreController", "提交分数",
                        Map.of("nickname", "string", "score", "int"),
                        Map.of("id", "long"),
                        Map.of("400", "invalid score"), List.of("B2"))),
                List.of(new ViewContract("index", "src/main/resources/templates/index.html",
                        "GameController", "游戏首页")),
                List.of(new FrontendCallContract("src/main/resources/static/app.js",
                        "POST", "/api/scores", "提交分数")),
                List.of());

        String legacy = "Original user request:\n" + data.userRequest + "\n\nProduct requirements:\n" + data.prd
                + "\n\nArchitecture and file responsibilities:\n" + data.structure
                + "\n\nRequired cross-layer contract:\n" + data.contract + "\n\n";
        String compact = DevelopmentMilestoneObjective.projectContext(data);

        assertFalse(compact.contains("FileBlueprint["));
        assertFalse(compact.contains("ApiEndpointContract["));
        assertFalse(compact.contains("PrdDocument["));
        assertTrue(compact.contains("POST /api/game/start"));
        assertTrue(compact.contains("POST /api/scores"));
        assertTrue(compact.contains("400=invalid score"));
        assertTrue(compact.contains("nickname=string"));
        assertTrue(compact.contains("src/main/resources/templates/index.html"));
        assertTrue(compact.length() <= legacy.length() * 0.65,
                "Expected >=35% shrink, got legacy=" + legacy.length() + ", compact=" + compact.length());
    }

    /** 构造包含当前范围和历史诊断的固定任务输入。 */
    private SoftwareStudioWorkflowData data(ProjectContract full, ProjectContract current) {
        var data = new SoftwareStudioWorkflowData("requested-capability");
        data.contract = full;
        data.milestoneState = new DevelopmentMilestoneState(2,
                List.of(new DevelopmentMilestoneState.Task("task", "task-goal", List.of("task-criterion"), false, "", "", "")),
                0, 0, "old-stop-diagnostic");
        data.sliceDeliveryPlan = new SliceDeliveryPlan(List.of(new DeliverySlice("task", "task-goal",
                List.of("task-criterion"), List.of(), current, List.of(), List.of())), List.of(), SliceDeliveryPlan.CURRENT_POLICY_VERSION);
        return data;
    }
}

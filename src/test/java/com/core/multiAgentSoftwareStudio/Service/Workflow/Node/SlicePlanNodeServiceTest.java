package com.core.multiAgentSoftwareStudio.Service.Workflow.Node;

import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ApiEndpointContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.Contract.ProjectContract;
import com.core.multiAgentSoftwareStudio.Model.Generation.FileBlueprint;
import com.core.multiAgentSoftwareStudio.Model.Generation.ProjectStructure;
import com.core.multiAgentSoftwareStudio.Service.Generation.BusinessMilestoneRefiner;
import com.core.multiAgentSoftwareStudio.Service.Generation.SlicePlanningService;
import com.core.multiAgentSoftwareStudio.Service.Source.SourceCodePathService;
import com.core.multiAgentSoftwareStudio.Service.Workflow.SoftwareStudioWorkflowData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlicePlanNodeServiceTest {
    private final SlicePlanNodeService service = new SlicePlanNodeService(
            new SlicePlanningService(new SourceCodePathService()),
            new BusinessMilestoneRefiner());

    /** 小型前后端项目（<=20 文件且 <=9 接口）直出单任务，跳过无谓拆分。 */
    @Test
    void smallProjectsUseSingleContinuousDevelopmentTask() {
        List<FileBlueprint> snakeFiles = new ArrayList<>();
        snakeFiles.add(bp("src/main/java/com/example/snake/config/GameConfig.java", "base", "shared-support"));
        snakeFiles.add(bp("src/main/java/com/example/snake/web/GlobalExceptionHandler.java", "base", "shared-support"));
        snakeFiles.add(bp("src/main/java/com/example/snake/controller/GameController.java", "controller", "snake-gameplay"));
        snakeFiles.add(bp("src/main/java/com/example/snake/controller/ScoreController.java", "controller", "score-leaderboard"));
        for (int i = 0; i < 13; i++) {
            snakeFiles.add(bp("src/main/java/com/example/snake/dto/Dto" + i + ".java", "base", "snake-gameplay"));
        }
        var data = new SoftwareStudioWorkflowData("简易贪吃蛇");
        data.structure = new ProjectStructure("com.example.snake", "SPRING_BOOT",
                "com.example.snake.SnakeGameApplication", snakeFiles);
        data.contract = new ProjectContract(List.of(
                ep("GET", "/", "GameController"),
                ep("POST", "/api/game/start", "GameController"),
                ep("POST", "/api/scores", "ScoreController"),
                ep("GET", "/api/scores/top", "ScoreController")),
                List.of(), List.of(), List.of());

        service.execute(data, msg -> { });

        assertEquals(1, data.sliceDeliveryPlan.slices().size());
        assertEquals("project-feature", data.sliceDeliveryPlan.slices().getFirst().id());
        assertEquals(17, data.sliceDeliveryPlan.slices().getFirst().files().size());
        assertEquals(4, data.sliceDeliveryPlan.slices().getFirst().contract().endpoints().size());
    }

    /** 超过阈值的大型项目仍正常走多切片与细化逻辑。 */
    @Test
    void largerProjectsStillUseMultiSlicePlanning() {
        List<FileBlueprint> files = new ArrayList<>();
        files.add(bp("src/main/java/com/example/blog/controller/ArticleController.java", "controller", "article-crud"));
        files.add(bp("src/main/java/com/example/blog/controller/CommentController.java", "controller", "comment-submit"));
        for (int i = 0; i < 22; i++) {
            files.add(bp("src/main/java/com/example/blog/dto/Item" + i + ".java", "base", "article-crud"));
        }
        var data = new SoftwareStudioWorkflowData("大型博客");
        data.structure = new ProjectStructure("com.example.blog", "SPRING_BOOT",
                "com.example.blog.BlogApplication", files);
        data.contract = new ProjectContract(List.of(
                ep("GET", "/articles", "ArticleController"),
                ep("POST", "/articles", "ArticleController"),
                ep("POST", "/articles/{id}/comments", "CommentController")),
                List.of(), List.of(), List.of());

        service.execute(data, msg -> { });

        assertTrue(data.sliceDeliveryPlan.slices().size() >= 2);
    }

    private FileBlueprint bp(String path, String layer, String batch) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return new FileBlueprint(name, path, layer, batch, "desc", List.of(), List.of());
    }

    private ApiEndpointContract ep(String method, String path, String controller) {
        return new ApiEndpointContract(method, path, "", "", controller, "desc");
    }
}

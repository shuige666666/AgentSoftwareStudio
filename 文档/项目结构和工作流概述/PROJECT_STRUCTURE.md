# 项目结构与包边界（V2 极简架构）

本文档记录 V2 架构重构后的包职责和代码放置规则，详细主流程见[工作流概述](./WORKFLOW.md)，架构决策与验收见[重构总览与问题诊断](../生成质量重构/00-重构总览与问题诊断.md)。

> 源码核对：2026-12-27，分支 `improve2-realTools-fail`（方案 A V2 彻底换血完成版）。[返回文档导航](../README.md)。

## 包职责

- `Controller`：HTTP 接口和 SSE 适配层（[SoftwareController.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Controller/SoftwareController.java)）。负责流式日志、15 秒 SSE 心跳保活、结构化错误事件、预览管理和基准入口。
- `Agent`：规划智能体（[PlanningAgent.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Agent/PlanningAgent.java)）、JSON 修复基类（`AbstractJsonAgent`）及直连模型调用执行器（[JsonPromptExecutor.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Agent/JsonPromptExecutor.java)）。已移除 LangGraph4j 套壳依赖。
- `Config`：Spring Bean 与配置属性绑定。核心包括全配置化的 [AiProperties.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Config/AiProperties.java) / [AiConfig.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Config/AiConfig.java)、[WorkspaceAgentLimitsConfig.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Config/WorkspaceAgentLimitsConfig.java) 及 `WorkspaceAgentAuditConfig`、`Config/Jackson`。
- `Service/Workflow`：直线主流程编排（[SoftwareStudioWorkflowService.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Workflow/SoftwareStudioWorkflowService.java)）、精简共享状态（`SoftwareStudioWorkflowData`）、轻量磁盘续接（`DevelopmentResumeService`、`RunStateService`）、运行摘要（`RunJournalService`、`VerificationResultService`）与两步节点（`Workflow/Node/PlanningNodeService`、`PersistenceNodeService`）。
- `Service/Generation`：依赖感知脚手架（[ProjectScaffoldService.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Generation/ProjectScaffoldService.java)）、紧凑 Markdown 规格渲染（[ProjectSpecFormatter.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Generation/ProjectSpecFormatter.java)）与开发入口（`BatchGenerationService`）。已彻底删除旧切片/批次/里程碑系统。
- `Service/AgentRuntime`：V2 单模式连续开发运行时：
  - [DevelopmentAgentRuntime.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/AgentRuntime/DevelopmentAgentRuntime.java)：极简开发主循环（无每 8 轮自动验证打断）与轻量停滞保护；
  - [AgentContextManager.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/AgentRuntime/AgentContextManager.java)：纯 Append-Only 前缀保护 + 75%→55% 滞回滑窗 + 尾部保护（零“读后即焚”）；
  - [WorkspaceTools.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/AgentRuntime/WorkspaceTools.java)：7 个零摩擦通用工具（`list_files`、`search_code`、`read_file`、`write_file`、`edit_file`、`bash`、`finish`）；
  - `DevelopmentSession`、`SurefireFailureFeedback`、`ToolCallAuditService`。
- `Service/Verification`：V2 权威验证引擎（取代原 `Service/Contract` 1,849 行正则解析器与旧 `WorkspaceCheckpointService`）：
  - [ProjectVerificationService.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Verification/ProjectVerificationService.java)：冻结独立快照执行**真实打包 + 实质业务测试核验 + 容器内 Spring Boot 启动冒烟**三门禁及可选外部行为验收；
  - [BasicSanityChecker.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Verification/BasicSanityChecker.java)：零误报基础结构与 README 核验。
- `Service/Workspace` & `Service/Source`：项目磁盘读写、`SourceCode` 路径规范化，以及 `.software-studio/` 元数据与 `delivery-report.md` 持久化。
- `Service/Preview`：生成 Spring Boot 项目的独立容器预览管理（`ProjectPreviewService`）。
- `Service/Metric`：OpenAI 兼容模型包装（`ObservedOpenAiCompatibleChatModel`，支持可选 `enable_thinking`）、Token 与远程 KV 缓存命中率统计（`LlmUsageMetricsService`）。
- `Service/Benchmark`：版本化基准案例、独立质量判定与外部 HTTP 行为验收（`BenchmarkRunnerService`、`BenchmarkQualityEvaluator`、`BenchmarkBehaviorEvaluator`）。
- `Tool`：Docker 隔离沙箱封装（[DockerSandboxService.java](../../src/main/java/com/core/multiAgentSoftwareStudio/Tool/DockerSandboxService.java)，支持断网只读持久工作区、`workspace:127.0.0.1` 映射、受控依赖预取和容器内 Spring Boot 启动冒烟）。
- `Model`：纯跨层数据模型与枚举（按 `Generation`、`Workflow`、`Tool`、`Metric`、`Benchmark`、`Preview`、`Response` 分类，不承载业务服务逻辑）。

## 放置规则

1. 新增智能体放 `Agent`，业务服务放对应 `Service/*` 子包，公共不可变 record 放 `Model/*`，基础设施封装放 `Tool`。
2. 禁止在 `Service/Verification` 中重新引入猜测前端 JS 写法的脆弱正则表达式；验证优先依托真实编译、真实测试与真实容器运行。
3. 上下文管理必须坚持 Append-Only 与尾部轮次保护，禁止在常规轮次改写固定前缀破坏 KV 缓存。

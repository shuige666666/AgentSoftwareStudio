# 软件生成工作流（V2 极简直线主链）

> 源码核对：2026-12-27，分支 `improve2-realTools-fail`（方案 A V2 彻底换血完成版）。架构设计细节见[01 目标架构与核心设计](../生成质量重构/01-目标架构与核心设计.md)。
>
> [文档导航](../README.md) · [项目结构与包边界](./PROJECT_STRUCTURE.md)

## 主流程概览

当前主入口为 [SoftwareStudioWorkflowService.generateProjectWithResult](../../src/main/java/com/core/multiAgentSoftwareStudio/Service/Workflow/SoftwareStudioWorkflowService.java)，采用无切片、无里程碑状态机、无外层修复循环的极简直线主链：

```text
用户需求
-> 1. PlanningNodeService.requirements（PlanningAgent：保留原需求，产出带 B1/B2 标识的 PrdDocument）
-> 2. PersistenceNodeService.initializeWorkspace & persist(REQUIREMENT)
-> 3. PlanningNodeService.design（PlanningAgent：仅输出包根/依赖/领域摘要/公开 API 与页面契约，不再预猜内部类蓝图）
-> 4. ProjectScaffoldService.bootstrap（按规划依赖自动预装 JPA/H2、Thymeleaf、WebSocket 并完成离线初始编译）
-> 5. PersistenceNodeService.persist(DESIGN)（写入 design.json、紧凑 project-spec.md 与脚手架规格）
-> 6. DevelopmentAgentRuntime（单模式连续会话：Append-Only 上下文 + 7 个零摩擦通用工具）
      - 自由编码（write_file / edit_file）并通过 bash 在断网容器内跑局部 mvn 编译/单测
      - 调用 finish（或纯文本尝试结束）-> 触发 ProjectVerificationService 权威三门禁验证
      - 失败则回注精炼诊断在同一会话原地修复；通过即交付
-> 7. 兜底验证与落盘：若会话因预算或停滞提前结束，对磁盘保留候选执行一次最终三门禁验收；保存 run-state.json、run-summary.json 与 delivery-report.md
-> 8. 返回源码、项目路径、三门禁验证结果与缓存/Token 用量（SSE 推送完成事件并注册可选预览）
```

## 核心组件职责

| 组件 | 当前主链中的职责 |
| --- | --- |
| `PlanningAgent` / `PlanningNodeService` | 两步轻量 JSON 规划（直连 `JsonPromptExecutor`）；强校验 `rootPackage`、`mainClassName` 归属、显式 HTTP 接口保留与 `B1/B2` 覆盖率 |
| `ProjectScaffoldService` | 渲染 LF 换行 Spring Boot 3.2.4 模板，按规划依赖预装基础 starter 并在开发前真实编译通过 |
| `ProjectSpecFormatter` | 渲染紧凑、字节稳定的 Markdown 项目规格作为开发会话固定消息 `[1]` |
| `DevelopmentAgentRuntime` | 驱动单模式连续开发循环，支持单次超时重试、临近预算温和提醒和轻量只读/重复停滞保护；**无周期性 8 轮自动全量验证打断** |
| `AgentContextManager` | 纯 Append-Only 前缀保护（未超 75% 逐字节不变）；超限触发 75%→55% 滞回压缩（先折旧写参数，再整轮归档），始终保护最近 4 轮完整交互 |
| `WorkspaceTools` | 提供 7 个通用工具：`list_files`、`search_code`、`read_file`、`write_file`、`edit_file`（无哈希要求、兼容 CRLF/LF、批量原子）、`bash`（不泄露宿主机路径）、`finish` |
| `ProjectVerificationService` | 在独立冻结快照上依次执行 **门禁 1（`mvn package` 打包）→ 门禁 2（`mvn test` + 实质业务测试核验）→ 门禁 3（断网容器内 Spring Boot 启动与 HTTP 冒烟）→ `BasicSanityChecker` → 可选 `BenchmarkBehaviorEvaluator`** |
| `RunStateService` / `DevelopmentResumeService` | 基于 `.software-studio/run-state.json`、`design.json` 和磁盘源码实现轻量断点续接（`/projects/{projectId}/resume`）与基准规划重放 |
| `ToolCallAuditService` / `LlmUsageMetricsService` | 逐条落盘 JSONL 工具审计，统计调用耗时、输入缓存命中 Token、未命中全价 Token 与远程缓存命中率 |

## 磁盘真相与产物目录

- 候选项目源码始终以磁盘目录为唯一真相（`.software-studio/`、`.git/`、`target/` 不计入候选业务源码）；
- `.software-studio/` 自动保存：`user-request.md`、`prd.json/md`、`design.json/md`、`project-spec.md`、`scaffold-spec.json`、`scaffold-build.json`、`run-state.json`、`run-summary.json`、`delivery-report.md`、`manifest.json`；
- 审计与权威验证快照独立保存在宿主机 `studio-run-logs/<projectId>/`（`tool-calls.jsonl` 与 `verifications/<uuid>/`），与交付产物解耦。

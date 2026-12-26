# 03 Phase A6：V2 端到端验收与 `qwen4-max` 模型标定报告

[重构总览](./00-重构总览与问题诊断.md) · [01 目标架构与核心设计](./01-目标架构与核心设计.md) · [02 实施路线与验证标准](./02-实施路线与验证标准.md) · [项目文档导航](../README.md)

> 验证日期：2026-12-27｜验证分支：`improve2-realTools-fail`（基线提交 `9ef09bf`，含 Phase A1–A5 全部换血及门禁 3 Docker 修复）
> 原始证据目录：`studio-run-logs/phaseA6-v2-validation-20261227/`（已被 `.gitignore` 忽略，保留在本机供复查）
> 预算纪律：严格按预定 **3 个主力模型基线槽位（`qwen3.7-flash`）+ 1 个单点强模型标定槽位（`qwen4-max`）** 执行，规划模型统一为 `qwen3.8-max-0902`，开发上限 `60` 轮 / `120` 工具调用；**0 次重跑替换、0 次代码作弊补丁**。

---

## 1 一句话结论

**方案 A（V2 极简现代内核）取得压倒性成功：4 / 4 实测槽位全部一次通过（含历史 `0/4` 的最难博客案例）。**

- **框架自伤彻底归零**：4 个槽位合计 **0 次“读后即焚”**、**0 次 API 超时**、**0 次 JSON 校验错误**、仅 **1 次**极轻量上下文压缩（仅折叠旧 `write_file` 参数，未丢弃任何轮次）。
- **远程 KV 缓存命中率全面跃升**：4 槽均值 **86.0%**（`short` **88.06%** / `poll` **85.84%** / `notes` **81.26%** / `blog-qwen4max` **89.02%**），大幅高于早期版 `3243ac8b`（74.6%）和退化版 `1cef941`（37.6%）。
- **真实交付从“半成品触顶”变成“完整可启动交付”**：此前 36/72 轮双双触顶未完成的便签（`notes-flash`），在 V2 中仅用 **24 轮开发**就一次通过打包 + 23 项业务测试 + 容器内 Spring Boot 启动冒烟；此前 `0/4` 的 `blog-form-behavior-v1`，在 `qwen4-max` 标定下仅用 **22 轮开发、1 次 `bash`、23,124 未命中输入 Token** 即 **24 / 24 外部 HTTP 行为检查全绿**。

---

## 2 四槽位实测总表

| 槽位 | 案例 | 规划 / 开发模型 | 开发轮次 / 工具 | 停止原因 | 打包 / 业务测试 / 冒烟 / 自检 | 外部 HTTP 行为 | 上下文压缩 / 读后即焚 | 缓存命中率 | 未命中输入 / 输出 Token | 总耗时 | 诚实评级（L0–L3） |
| --- | --- | --- | --- | --- | --- | --- | --- | ---: | ---: | ---: | --- |
| **`short-flash`** | `url-shortener-behavior-v1` | `qwen3.8-max-0902` / `qwen3.7-flash` | **32 / 32** | `COMPLETED`（1/1 `finish`） | 全过（26/0/0） | **PASS（5 / 5）** | **0 / 0** | **88.06%** | 37,487 / 17,401 | 6m31s | **L3**（有轻微竞态备注） |
| **`poll-flash`** | `poll-system-behavior-v1` | `qwen3.8-max-0902` / `qwen3.7-flash` | **46 / 46** | `COMPLETED`（2 次 `finish` 修复） | 全过（19/0/0） | **PASS（8 / 8）** | **1 / 0**（仅折旧写） | **85.84%** | 113,698 / 36,072 | 11m21s | **L3***（内部集合未同步，见第 4 节） |
| **`notes-flash`** | 自由需求「简易便签」 | `qwen3.8-max-0902` / `qwen3.7-flash` | **24 / 24** | `COMPLETED`（1/1 `finish`） | 全过（23/0/0，`/` 与 `/api/notes` 冒烟过） | N/A | **0 / 0** | **81.26%** | 57,506 / 20,266 | 7m07s | **L2+**（未显式配 H2 文件 URL，见第 4 节） |
| **`blog-qwen4max`** | `blog-form-behavior-v1` | `qwen3.8-max-0902` / **`qwen4-max`** | **22 / 22** | `COMPLETED`（1/1 `finish`） | 全过（30/0/0，`/articles` 等冒烟过） | **PASS（24 / 24）** | **0 / 0** | **89.02%** | **23,124** / 25,581 | 7m30s | **L3** |

> 注：以上每槽 `finish` 调用率 **100%**（对比旧手工运行 3/4 从未调用 `submit_checkpoint`）；4 份产物 `pkgMismatches = []`（**0 跨包错位**）、`mentionsMvnw = False`（**0 虚假 Wrapper**）、全部通过门禁 3 断网容器内真实 Spring Boot 启动与 HTTP 冒烟。

### 2.1 工具调用结构与稳定性

| 槽位 | `list_files` | `read_file` | `write_file` | `edit_file`（失败） | `bash` | `finish`（通过/总次） | API 失败 / 超时 / JSON 错误 |
| --- | ---: | ---: | ---: | --- | ---: | --- | --- |
| `short-flash` | 1 | 3 | 16 | 0（0） | 11 | 1 / 1 | **0 / 0 / 0** |
| `poll-flash` | 2 | 7 | 15 | 9（1） | 11 | 1 / 2 | **0 / 0 / 0** |
| `notes-flash` | 1 | 2 | 10 | 3（0） | 7 | 1 / 1 | **0 / 0 / 0** |
| `blog-qwen4max` | 1 | 2 | 16 | 1（0） | **1** | 1 / 1 | **0 / 0 / 0** |

**关键观察**：
- 新增的 `write_file` 和去哈希 `edit_file` 彻底消灭了旧版 `apply_patch` 格式拒写和 `STALE_FILE` 死循环：4 槽合计 **57 次 `write_file` 零失败**，**13 次 `edit_file` 仅 1 次失败并立刻自愈**。
- **`poll-flash` 验证了“权威验证失败回流原地修复”闭环**：第 1 次 `finish` 时打包/18 项测试/冒烟虽过，但外部行为检查精准拦截缺陷，诊断回注同一会话后，`qwen3.7-flash` 自行修复并补测至 19 项，第 2 次 `finish` 即全绿 8/8 通过。

---

## 3 与 V1 历史基线 1:1 硬核对比

| 指标 | 旧早期版 `3243ac8b`（`2026-10-05`） | 旧退化版 `1cef941`（`2026-10-05`） | 旧手工运行（`2026-10-07`） | **V2 新内核（Phase A6）** |
| --- | ---: | ---: | ---: | ---: |
| **同款 `qwen3.7-flash` 远程 KV 缓存命中率** | 74.6% | 37.6% | — | **81.26%～88.06%**（4 槽均值 86.0%） |
| **读后即焚（0 轮存活清空）** | 0 / 78 文件 | **75 / 199（37.7%）** | 便签 T66 / 贪吃蛇 T70-71 | **0 次（0.0%）** |
| **上下文压缩次数** | 10（6 槽） | **89（6 槽）** | 高频 | **1（4 槽合计，且仅折旧写）** |
| **规划阶段耗时 / 超时** | 未测（复用旧规划） | 未测（复用旧规划） | 贪吃蛇连续 2 次 **480s 超时** | **98s～184s（0 超时、0 包错位）** |
| **便签自由需求（36/72 轮）** | — | — | **36/72 轮双双触顶未完成 + 7 条正则误报** | **24 轮完成 + 三门禁全过（0 误报）** |
| **短链接 HTTP 行为验收** | 5/5（缺 README/JAR 路径错） | 5/5（缺 README + 原测试挂） | — | **5/5 + 26/26 业务测 + README/JAR 准确** |
| **投票 HTTP 行为验收** | 8/8（缺 README） | 8/8（1 份 JAR 路径错） | — | **8/8 + 19/19 业务测 + README/JAR 准确** |
| **博客 HTTP 行为验收（最难）** | 11/11/2 & 3/11/10（**0/2**） | 11/8/5 & 1/4/19（**0/2**） | — | **`qwen4-max`：24/24（1/1），仅 22 轮** |
| **交付资料 `README.md` 准确率** | 多数缺失或 JAR 路径错误 | 多数缺失或虚称 Wrapper | 未写完 | **4 / 4 齐全，无虚假 Wrapper，JAR 名完全匹配** |

---

## 4 源码人工抽查（诚实记录残余不足）

按照阶段三纪律，行为检查和门禁通过不代表源码毫无瑕疵。人工抽查 4 份生成工程的实际源码后确认：

1. **脚手架依赖自动预装完全生效**：
   - `notes-flash` 的 `pom.xml` 开局自动包含 `spring-boot-starter-data-jpa` 与 `h2`；
   - `blog-qwen4max` 的 `pom.xml` 开局自动包含 `spring-boot-starter-thymeleaf`；
   - 全部 4 份产物 `src/main/java/**/*.java` 严格归属 `rootPackage`，**0 处组件扫描断裂**。
2. **`qwen3.7-flash` 的细微质量天花板（模型能力边界实证）**：
   - **`poll-flash`**（[Poll.java](../../ai_generated_projects/online-voting-system_20261227_013731/src/main/java/com/example/voting/model/Poll.java)、[PollService.java](../../ai_generated_projects/online-voting-system_20261227_013731/src/main/java/com/example/voting/service/PollService.java)）：外层用了 `ConcurrentHashMap` 和 `AtomicLong`，但 `Poll` 内部的 `counts`（`HashMap`）与 `voters`（`HashSet`）仍未同步，`hasVoted → addVote → registerVoter` 为非原子复合操作。高并发同 voterId 同时请求下仍存在理论竞态——这与 `2026-10-05` 报告中的表现一致，说明 **V2 解决了框架阻断，但并发细粒度原子性仍取决于模型自身严谨度**。
   - **`notes-flash`**（[application.properties](../../ai_generated_projects/simple-sticky-notes-notebook_20261227_014850/src/main/resources/application.properties)）：虽然实体 `Note`、仓库 `NoteRepository`、JPA+H2 依赖、前端 `index.html` 和 23 项测试全部落盘通过，但 `application.properties` 仅写了 `spring.application.name`，未显式配置 `spring.datasource.url=jdbc:h2:file:./data/...`，因此实际运行时回落为 H2 默认内存库（用户请求未强制要求磁盘持久化，故算合理通过，但不如文件库完善）。
   - **`short-flash`**（[ShortLinkService.java](../../ai_generated_projects/short-link-service_20261227_013032/src/main/java/com/example/shortlink/service/ShortLinkService.java)）：`createLink` 中 `while (store.containsKey(code)); store.put(...)` 存在极小概率并发冲突覆盖（若改用 `putIfAbsent` 更严谨）。
3. **`qwen4-max` 单点标定结论**：
   - 在完全相同的 V2 框架、零代码改动下，`qwen4-max` 在历史最难的 `blog-form-behavior-v1` 上一次性交付 **8 个后端类 + 6 个页面/样式模板 + 30 项业务测试 + 准确 README**，**24 / 24 外部 HTTP 行为检查全绿**，且开发阶段仅用 **22 轮、1 次 `bash`、23,124 未命中输入 Token**——直接证明 **V2 框架已无明显短板，复杂场景的最终质量上限与轮次效率可由模型选型直接兑现**。

---

## 5 后续可选演进（非阻断）

Phase A1–A6 目标已全部达成，系统可进入正常使用或按需做少量轻量增强：
1. **默认模型策略**：日常低成本开发保持 `qwen3.7-flash`（简单/中等项目已能高命中率一次通过）；复杂多页面或强一致性场景可通过 `application.yml` 直接将 `studio.ai.coder.model` 切至 `qwen4-max`。
2. **可选优化 1（规划提速）**：目前 `blog-qwen4max` 总耗时 7m30s 中有 **3m04s** 耗在 `qwen3.8-max-0902` 规划阶段，后续可测试将 `studio.ai.planner.model` 切到更快的强模型（如 `qwen4-max` 或关/调思考强度）进一步压低首响时间。
3. **可选优化 2（提示词微调，无需改架构）**：若希望 `qwen3.7-flash` 产出更严谨的并发代码，可在 `DevelopmentAgentRuntime` 系统提示中增加一句简短通用工程准则（如“共享可变状态优先用原子/同步复合操作，避免 check-then-act 竞态”）。
4. **遗留真容器测试**：A6 运行期间发现的门禁 3 `target/` 被误删 Bug 已在 `9ef09bf` 修复并经真实 Docker 3/3 验证通过。

# 开发与验证

[手册首页](../README.md) · [工程规范](../../AGENTS.md) · [架构与代码入口](architecture.md) · [启动开发环境](../getting-started/quickstart.md)

## 新开发者和 AI 的阅读路线

从[一次真实执行的对象、代码和关联查询](engineering.md)入手，再读下方负责该阶段的设计。确定跨模块影响后按[工程规范](../../AGENTS.md)实现。遇到设计与现场不一致，先核对发行提交、部署配置和运行快照，再修改代码或文档。旧版实施记录只用来还原背景。

## 跨模块回归

[从定时检查到发布](continuous-delivery.md)说明补查、复核和指标。对照[新一轮 24 个仓库复验](git-build-recheck.md)区分识别、构建、运行和真实升级。

推送和合并请求通过[业务流程检查](../../.github/workflows/platform-flows.yml)自动运行 `bash tools/check.sh flows`。本地使用 JDK 21、Maven、Python 3.12 和 Node.js 22，首次执行前在 web 目录运行 `npm ci`。提交前先检查受影响的正常、失败和兼容路径，发行前仍运行[全量验证](../releases/README.md)。

| 业务路径 | 必须同时成立的条件 | 回归入口 |
| --- | --- | --- |
| [识别工具链](automatic-build.md) | 预览、自动接入、缓存和复核对可选工具的要求一致。扩展工具的一段及两段锁要求整个区间都符合约束，三段及以上精确匹配，Worker 再检查实测版本 | `AutomaticToolchainFlowTest`、`ToolchainCatalogTest`、`test_toolchain` |
| [上游发行附件](../projects/git-forges.md) | GitLab 原链接不合规时检查备用地址。两者都必须通过同一套仓库、标签和附件校验 | `ForgeReleasesTest` |
| [依赖下载](../operations/dependency-sources.md) | 仅使用授权出口和私仓路径，故障按租约、生态和实际出口隔离，缓存命中不计请求。失败构建也能保留下载报告 | `test_dependency_routes`、`DependencyReportsTest`、`DependencySourcesApiTest`、`DsmPublishingFlowTest` |
| [验收模板](../verification/templates.md) | 组合修订不能再次嵌套，同一模板早期的普通修订仍可复用 | `VerificationApiTest`、`managedRules.test.mjs` |
| [审批与自动发布](../platform/device-targets.md) | 切换模式保留证据要求，发布事务复查设备和制品。旧版固件目标与已绑定设备的目标均不可误删 | `SpkRuntimeTargetTest`、`deviceApproval.test.mjs` |
| Git 与 Python 资源 | 固定原始标签和提交，单层仓库只对通用 Git 开放。同目录 lock 优先。Python 资源从明确目标和锁定解释器推导 | `ToolDeclarationsTest`、`test_git_acquire`、`workflowResources.test.mjs`、`test_auto_dependencies` |
| 查询出口与证据 | 版本查询和下载分别授权。项目测试状态与编译结论分别判定 | `ToolchainCacheTest`、`BuildProjectTestsTest`、`WorkflowBuildsTest`、`buildLog.test.mjs` |
| 多架构发布 | Compose 目标与策略一致。先选兼容历史包再核对原包，验收镜像同时核对平台和身份，发布复核目标 | `containerRecipes.test.mjs`、`test_application_upgrade`、`test_acceptance_platform`、`WorkflowAcceptanceTest`、`DsmPublishingFlowTest` |

上述检查使用本地样本、临时库和模拟网络。设备实机验证、私有仓库授权、候选发行包升级和线上切换需分别记录结果。

## 通用构建验证

[正式流水线的自动验证协议与复验](workflow-auto-verify.md) · [24 个仓库的正式流水线验证记录](git-workflow-verification.md) · [创建自动验证流水线](../projects/automatic-verification.md)

[24 个公开仓库从零自动验证](git-cold-delivery.md) · [历史固定提交的构建结果](git-build-matrix.md) · [套件、上游项目与设备的硬编码审计](project-coupling.md)

## 技术设计

先看[平台架构](architecture.md)，了解服务端如何保存业务状态、如何关联磁盘上的安装包，以及发布后 DSM 如何选择版本。沿一次构建追踪时，先找到下表的记录，再决定在哪个模块排查。

| 阶段 | 需要核对的记录 | 设计与测试 |
| --- | --- | --- |
| 识别编译环境 | 固定提交、声明证据、目标架构、预设和摘要锁 | [自动接入和复核](automatic-build.md) · [按仓库证据选择验收项](onboarding-review.md) · [六类连接与目录策略](../operations/network.md) |
| 上游出现变化 | 项目、触发入口、计划时间、检查结果和关联运行 | [调度、版本判定和并发限制](scheduling-design.md) |
| 运行推进到节点 | 运行 ID、步骤快照、前置状态和构建任务 ID | [流水线执行、分支和失败恢复](workflow-design.md) |
| 构建开始或持续排队 | 任务 ID、尝试记录、领取实例和池事件 | [Worker 的创建、领取和回收](worker-design.md) |
| 安装包进入套件源 | 制品 ID、文件摘要、发布事件和 DSM 请求目标 | [入库与发布一致性](architecture.md#从构建结果到正式发布) |

## 先找到负责的模块

| 改动 | 入口与验证 |
| --- | --- |
| 后端 API、认证、调度与制品状态 | [服务端](../../server/README.md) · [页面到实现的映射](architecture.md#从页面找到实现) · [SQLite 表](architecture.md#数据和配置) |
| 工作台菜单、表单与流程图 | [前端](../../web/README.md) · [实际菜单说明](../README.md#按工作台菜单查找) |
| 构建、执行资源、组包或隔离验收 | [Worker](../../worker/README.md) · [运行文件清单](../../worker/runtime.list) · [受管池](../operations/resources.md#接入受管实例池) |
| 发行文件和升级 | [部署方式](../operations/operations.md) · [发版核对](../releases/README.md) |

接入一个项目时，先判断已有模板、节点参数或可信验收声明能否覆盖。版本来源、目录、镜像、接口和业务样本属于配置。只有协议能力不足时才扩展运行代码，并为已有行为、另一套参数与失败路径准备测试。参考[自动构建范围](automatic-build.md)、[项目接入](../projects/README.md)和[原生升级协议](../verification/schema-verification.md)。

## 在提交前复核

先按[环境说明](architecture.md#构建和测试)准备 Java、Node.js、Python 和依赖，在 `web/` 下执行 `npm ci`。回到仓库根目录，执行 `bash tools/check.sh all` 运行本地检查。开发过程中可将 `all` 换成 `server`、`web`、`worker`、`deploy` 或 `docs`，也可给出多个模块，例如 `bash tools/check.sh docs deploy`。

1. 按[构建与测试](architecture.md#构建和测试)运行受影响模块的检查。变更 Worker 运行文件时，同步更新清单和两种发行包的校验。记录哪些测试需要额外设备、镜像或数据库。
2. 更新对应手册。每个主题从分区目录页进入，示例链接要指向仓库中实际存在的文件。移动目录时同步修改相对链接、命令和双语首页。
3. 在仓库根目录执行下列离线检查。链接检查验证本地文档、目录、标题、图片和操作命令使用的脚本路径，不访问外站，也不执行部署命令。

```sh
python3 -B tools/docs/check-links.py
python3 -B tools/docs/roadmap-progress.py --check-local
python3 -B -m unittest discover -s tools/docs
```

## 进度和历史

[四阶段清单](roadmap.md)记录任务编号、勾选与验收依据。[1.0 后续计划](v1-follow-up.md)列出待补的线上和设备验证。变更勾选与证据后可执行 `python3 -B tools/docs/roadmap-progress.py --update` 更新汇总。`--check-local` 只核对本地清单，现场测试仍需对应证据。过去的设计和单次实测保留在[历史资料](../archive/README.md)。

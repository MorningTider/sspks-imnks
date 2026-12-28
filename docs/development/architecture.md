# 平台架构与开发

[文档导航](../README.md) · [开发与验证](README.md) · [开发规范](../../AGENTS.md) · [启动开发环境](../getting-started/quickstart.md) · [历史设计](../archive/README.md)

## 组件职责与技术选择

平台将版本检测、任务执行、审批和供源分开。判断某一步是否完成，要看负责该步骤的记录。例如 Worker 回传成功后，仍需检查安装包是否通过审批、是否已发布、目标设备是否兼容。

| 设计选择 | 解决的问题 | 约束 |
| --- | --- | --- |
| Vue 工作台调用 Spring Boot API | 页面负责编辑和显示，服务端统一判定权限、输入和状态转换 | 新入口也必须经过相同的权限与发布检查。隐藏按钮无法阻止直接调用接口 |
| SQLite 保存定义、运行、任务和发布事件 | 服务重启后可以依据持久记录继续判断任务归属与进度 | 同一数据库同时只有一个写入者。增加 Worker 数量能扩展构建能力，数据库写入仍要排队 |
| 文件系统保存 SPK 等大文件，数据库记录身份、大小和摘要 | 查询版本和状态时可直接使用元数据 | 数据库事务无法撤销任意文件操作。迁移和恢复需要同时核对记录与文件 |
| HTTP Worker 主动领取任务 | 平台按队列分配执行权，构建主机可以独立扩展 | 领取后有租约期限，失联实例恢复时可能已失去提交结果的权限 |
| 按请求生成 DSM 目录 | 同一套件可以同时服务不同架构、机型和系统版本 | 目录响应只说明该请求可见的版本。下载链路、安装与运行要分别验证 |

[认证配置](../../server/src/main/java/com/morningtider/spk/auth/config/SecurityConfiguration.java)将工作台会话与无会话的 `/api/worker/**` 分开。池管理器可以协调实例与申请身份，执行实例负责预检、领取和回传。[Worker 接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java)把执行账号和租约关联。排查时用任务 ID 和尝试记录关联两端日志，避免记录可用于认证的凭证或租约原文。

项目差异保存在项目配置、配方修订、节点参数和验收声明中。扩展平台功能时按输入格式、协议或执行能力划分，避免按仓库名、来源地址或套件 ID 选择特殊实现。参见[工程规范](../../AGENTS.md)和[自动构建能力范围](automatic-build.md)。

## 一次发布经过哪些组件

```mermaid
flowchart LR
    Admin["Vue 工作台"] --> API["Spring Boot API"]
    Schedule["项目调度"] --> Flow["流水线"]
    API --> Flow
    Flow --> Queue["构建队列"]
    Worker["Worker"] -->|"领取任务、回传产物"| Queue
    Queue --> Review["校验与审批"]
    Review --> Local["已发布的本地包"]
    Local --> Web["网页目录"]
    Local --> DSM["DSM 目录"]
    External["第三方实时源"] --> DSM
    NAS["群晖套件中心"] -->|"按设备查询"| DSM
    NAS -->|"按目录链接下载"| Host["平台文件或第三方原站"]
```

1. 工作台保存项目、流水线定义和构建修订。手动、定时、Webhook 等入口按已保存配置启动运行。[调度器](scheduling-design.md)按入口策略判断是否复用已有运行，查询版本时无需每次下载完整仓库。
2. [流水线](workflow-design.md)为每次运行保存执行快照。源码路径先固定提交，生成应用归档，再根据组包修订生成安装包。成品 SPK 路径沿用上游包，可直接进入校验。
3. 运行可以包含多个节点和构建任务。[Worker](worker-design.md) 领取任务后按租约回传状态、日志和文件。同一任务重试会产生新的尝试记录。定位失败时同时保留运行 ID、节点和构建任务 ID。
4. 审批使用实际产物及其验证记录。公开发布受套件保护、版本规则和审批结果约束。正式目录按请求参数选择兼容版本，随后合并启用的外部条目。

## 从页面找到实现

前端入口为 [App.vue](../../web/src/App.vue)。`/#admin` 切换到[工作台](../../web/src/pages/AdminPage.vue)，菜单和登录状态在这里维护。后端从 [PlatformApplication](../../server/src/main/java/com/morningtider/spk/PlatformApplication.java) 启动。普通 JSON 接口遵循[统一响应约定](../../AGENTS.md)。

| 范围 | 前端或请求入口 | 后端实现 |
| --- | --- | --- |
| 注册、会话与权限 | [请求封装](../../web/src/api/request.ts) | [auth](../../server/src/main/java/com/morningtider/spk/auth/) |
| 项目、资源和 GitHub 查询 | [上游资源](../../web/src/pages/UpstreamResourcesPage.vue) | [版本服务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GithubUpstreamVersionService.java) · [凭证](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitCredentialServiceImpl.java) |
| 画布、触发和执行 | [流水线](../../web/src/pages/AdminWorkflowPage.vue) · [调度](../../web/src/pages/AdminSchedulesPage.vue) | [图校验](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java) · [调度](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowScheduling.java) · [运行](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java) |
| 任务与执行端协议 | [运行监控](../../web/src/pages/AdminWorkflowMonitorPage.vue) · [日志检索](../../web/src/pages/AdminWorkflowLogsPage.vue) | [任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) · [Worker 接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java) |
| SPK 检查、存储与状态 | [安装包列表](../../web/src/pages/AdminPackagesPage.vue) · [版本详情](../../web/src/components/PackageVersionDialog.vue) | [包存储](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java) · [兼容性](../../server/src/main/java/com/morningtider/spk/artifact/support/DsmCompatibility.java) |
| DSM 目录与保留策略 | [目录入口](../../server/src/main/java/com/morningtider/spk/repository/controller/DsmRepositoryController.java) | [正式源](../../server/src/main/java/com/morningtider/spk/repository/service/impl/DsmRepositoryServiceImpl.java) · [分类](../../server/src/main/java/com/morningtider/spk/repository/dto/DsmCategoryDto.java) · [清理](../../server/src/main/java/com/morningtider/spk/repository/service/impl/RepositoryRetentionServiceImpl.java) |
| 第三方源 | [第三方套件源](../../web/src/components/ExternalCatalogPanel.vue) | [source](../../server/src/main/java/com/morningtider/spk/source/) · [实时读取](../../server/src/main/java/com/morningtider/spk/source/component/LiveDirectoryReader.java) |
| NAS Agent 配置和采集脚本维护 | [设备详情](../../web/src/components/DeviceAgentPanel.vue) | [设备模块](../../server/src/main/java/com/morningtider/spk/device/) · [受管目录与脚本](../../server/src/main/resources/device/) |
| 系统设置与外部集成 | [系统设置](../../web/src/components/PlatformSettingsPanel.vue) | [platform](../../server/src/main/java/com/morningtider/spk/platform/) · [ai](../../server/src/main/java/com/morningtider/spk/ai/) · [mcp](../../server/src/main/java/com/morningtider/spk/mcp/) |

### NAS Agent 采集脚本维护

Agent 通过 HTTPS 主动上报。配对、心跳、页面刷新和平台升级都不能触发远程改写。管理员在工作台分别授权版本检查和升级，服务端通过已信任的 SSH 连接核对当前设备的受管目录，只允许使用本次平台发行包中的 `inventory.sh`。手动部署的路径不在维护范围内。

检查只比对摘要，升级遇到相同摘要跳过写入。替换脚本时保留运行进程、设备令牌和原清单来源，用新的完整上报验证采集。采集失败须保护原文件，连接中断时不能从平台请求结果推断远端文件状态，应重新检查。参见[操作步骤](../verification/device-agent.md#更新监控采集脚本)及[本地回归](../verification/device-agent.md#本地回归)。

## Worker 模块

- [build-worker.py](../../worker/build-worker.py)调用[执行器](../../worker/sspks/runtime/worker.py)完成预检、领取与执行。[实例池](../../worker/sspks/runtime/sspks_pool.py)按平台指令管理进程，[资源回收](../../worker/sspks/runtime/sspks_reclamation.py)处理退出后的实例目录和容器。[传输](../../worker/sspks/runtime/sspks_transport.py)和[工作区](../../worker/sspks/runtime/sspks_workspace.py)负责通信及临时资源。
- [取源](../../worker/sspks/sources/sspks_sources.py)、[依赖](../../worker/sspks/build/sspks_dependencies.py)、[镜像](../../worker/sspks/sources/sspks_images.py)分别处理输入。[配方](../../worker/sspks/packaging/sspks_recipe.py)与[步骤](../../worker/sspks/build/sspks_steps.py)协调执行。
- [build-application.sh](../../worker/build-application.sh)输出应用归档，[package-spk.py](../../worker/package-spk.py)处理组包入口。[套件元数据和菜单](../../worker/sspks/packaging/sspks_package.py)、[升级钩子](../../worker/sspks/upgrade/sspks_upgrade.py)、[原生运行](../../worker/sspks/packaging/sspks_native.py)和 [Compose](../../worker/sspks/packaging/sspks_compose.py)对应不同的套件行为。
- 变更 Worker 文件或协议时，同步检查 [macOS 交付目录](../../deploy/macos/stage-macos.sh)、[systemd 打包清单](../../deploy/systemd/package-systemd.sh)和[升级脚本](../../deploy/systemd/upgrade-systemd.sh)。平台升级不会改写已经发行的 SPK。

## 数据和配置

默认值见 [application.yaml](../../server/src/main/resources/application.yaml)。SQLite 表结构集中在 [schema.sql](../../server/src/main/resources/db/schema.sql)，自定义 MyBatis 查询放在 [mapper](../../server/src/main/resources/mapper/)。安装包、依赖缓存和镜像归档使用文件系统，数据库保存标识、摘要及状态。

默认数据库为 `./data/platform.db`，制品目录为 `./data/artifacts`，均相对于服务工作目录。部署可通过 `DATABASE_URL` 和 `SPK_STORAGE` 覆盖。默认连接池上限为 4，连接启用外键、WAL、`synchronous=FULL` 和 5000 毫秒的锁等待。读事务可持有旧快照。写操作需要以当前修订、预期状态或租约为条件，检查实际更新行数，防止旧请求覆盖已提交的变更。

| 要追溯的内容 | 主要数据表 |
| --- | --- |
| 项目配置、上游版本、固定资源 | `upstream_projects`、`upstream_observations`、`spk_upstream_resource_revisions` |
| 检查与补查 | `upstream_workflow_schedules`、`upstream_workflow_schedule_checks`、`upstream_workflow_schedule_retries` |
| 流程与节点 | `upstream_workflows`、`upstream_workflow_runs`、`upstream_workflow_node_runtimes` |
| 构建修订、任务、尝试日志 | `spk_build_pipeline_revisions`、`spk_build_tasks`、`spk_build_attempt_logs` |
| 池策略、实例和伸缩事件 | `spk_worker_pools`、`spk_worker_instances`、`spk_worker_pool_events` |
| 发布与实机证据 | `spk_artifacts`、`spk_publication_events`、`spk_runtime_checks` |
| DSM 分类、保留策略与升级规则 | `spk_dsm_categories`、`spk_package_retention`、`spk_build_upgrade_policies` |
| 第三方源与解析配置 | `spk_external_sources`、`spk_external_feeds`、`spk_external_feed_adapters` |

表用途和字段含义以中文保存在 SQLite 的 `spk_schema_comments` 表中。表说明的 `column_name` 为空字符串。支持 SQL 查询的数据库工具均可读取。下面的只读查询显示安装包表的说明。

```sql
SELECT column_name, description
FROM spk_schema_comments
WHERE table_name = 'spk_artifacts'
ORDER BY column_name;
```

## 从构建结果到正式发布

以下以 Worker 回传正式 SPK 为例。应用归档、脚本输出和试构建有各自的保存路径，任务成功也可能没有可发布的 SPK。

1. **准备并核对文件。** [构建任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java)在结果写事务前暂存 SPK，读取包信息并计算摘要。按任务要求核对已批准的 INFO、升级演练和原生部署约束。这样大文件传输期间无需一直持有数据库写锁。
2. **确认结果归属。** 在事务内按任务 ID、`RUNNING` 状态、租约 ID 和有效期更新任务。若同一租约已有终态，重复回传可读回原结果。其他失效租约不能把自己的产物挂到新一次尝试上。
3. **关联文件与制品。** [包存储服务](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java)的 `storePrepared` 以套件 ID、版本、架构作为唯一组合。允许复用的同摘要记录沿用原 ID，摘要冲突拒绝覆盖。新包保存为 `DRAFT`，记录来源，并在存储目录内以原子移动生成 `<制品 ID>.spk`。任务和制品的关联在同一事务提交。若事务回滚，回调尝试删除已移动的文件。
4. **批准与发布。** 常规路径为 `DRAFT → APPROVED → PUBLISHED`。发布时重新检查文件快照、来源、签名和依赖，并按配置核对升级、验收和多架构证据。状态更新要求旧状态仍然匹配，同时写入发布事件。下架进入 `UNLISTED`，通过检查后可重新发布。撤回进入 `WITHDRAWN`，再次发布前需要重新批准。
5. **为设备选版本。** [正式源服务](../../server/src/main/java/com/morningtider/spk/repository/service/impl/DsmRepositoryServiceImpl.java)的 `catalog` 按[供源规则](../../server/src/main/java/com/morningtider/spk/repository/support/DsmSupplyPolicy.java)为每个套件选取目标设备可用的最新本地版本，再补入没有同 ID 本地候选的外部条目。验收目录单独检查指定文件。设备看到验收包不代表正式目录已经更新。

## 故障边界与恢复依据

| 中断位置 | 可能保留的状态 | 处理方式 |
| --- | --- | --- |
| 上游查询或 Worker 传输 | 一条调度检查、等待补查的记录或一次失败尝试 | 先按运行 ID 核对是否已入队，再核对失败阶段和[允许自动重试的条件](scheduling-design.md)。避免重复触发已有任务 |
| 文件移动之后、数据库提交之前 | 正常回滚会尝试删除文件，进程突然退出或清理失败时可能留下无记录文件 | 对照存储路径、制品 ID、摘要和服务日志确认。孤立文件不能作为已发布依据 |
| 校验与发布之间文件或状态发生变化 | 草稿或已批准记录仍存在，发布请求被拒绝 | 重新获取记录与校验结果，核对证据和最近的发布事件。不要直接改表跳过发布检查 |
| 删除或永久清理期间 | 删除版本可能停留在 `DELETING`，保留清理记录的流程可能停留在 `PURGING` | 检查存储可写性和当前引用，通过原操作重试。前者完成后移除版本记录，后者完成后保留 `PURGED` 状态 |
| 外部请求已送达，运行结果尚未写回 | 接收端可能已经产生业务变更 | 对照接收端处理记录与[节点幂等键](workflow-design.md#并发幂等与恢复)判断是否需要重试。数据库回滚无法撤销外部动作 |

恢复平台时按[备份与隔离恢复演练](../operations/platform-backup.md)核对数据库、SPK、固定依赖和单独托管的密钥。平台备份范围不含 NAS 上已安装应用的业务数据。

## 核心回归场景

- [发布集成测试](../../server/src/test/java/com/morningtider/spk/repository/DsmPublishingFlowTest.java)覆盖 SQLite 并发读写、暂存期间租约到期、任务关联失败回滚和校验后文件变化。
- [保留策略测试](../../server/src/test/java/com/morningtider/spk/repository/RepositoryRetentionTest.java)覆盖过期清理预览、并发领取、引用变更和失败重试。
- [目录测试](../../server/src/test/java/com/morningtider/spk/repository/DsmRepositoryTest.java)覆盖按 DSM 版本、机型与架构筛选，以及新版本不兼容时保留旧版本。

## 构建和测试

以下命令从仓库根目录执行。后端使用 JDK 21 和 Maven。前端使用 Node.js 22.22 和 npm。Worker 测试使用 Python 3.12、Pillow 和 packaging，建议在虚拟环境中安装。Python 3.9 缺少测试使用的 `contextlib.chdir` 和归档接口。

```sh
mvn -f server/pom.xml test
(cd web && npm ci && npm run typecheck && npm test && npm run build)
worker_venv="$(mktemp -d)"
python3.12 -m venv "$worker_venv"
. "$worker_venv/bin/activate"
python -m pip install Pillow packaging
(cd worker && python -B -m unittest discover -s . -p 'test_*.py')
```

- Maven 的 `package` 阶段也会运行后端测试。Mockito 测试需要允许 JVM 加载测试代理。
- Java 和 Vue 格式检查在 `web/` 中运行 `npm run format:check`。本地开发按[快速开始](../getting-started/quickstart.md)运行。要构建发布包，请查看[部署手册](../operations/operations.md)。
- 自动化测试覆盖代码行为。套件安装、服务启动、升级数据保留和 DSM 推荐展示需要[目标设备验收](../platform/publishing.md#dsm-升级与恢复)。

## 修改功能时同步维护文档

用户能操作的功能写到相应手册。菜单改名时核对[导航](../README.md)和操作步骤。变更默认值时一并核对服务配置、工作台表单和部署模板。设计提案和单次验收记录放在[归档](../archive/README.md)，保留对应版本和日期。

提交前从仓库根目录执行 `python3 -B tools/docs/check-links.py`。它会离线检查当前手册、示例和归档的相对链接、图片及 Markdown 标题锚点。外部站点和产品行为需要另行核对。

# 平台架构与开发

[文档导航](../README.md) · [开发与验证](README.md) · [开发规范](../../AGENTS.md) · [启动开发环境](../getting-started/quickstart.md) · [历史设计](../archive/README.md)

SSPKS 将上游项目变成 DSM 可安装、可追溯的 SPK。输入可以是固定提交、已构建的应用归档或现成的 SPK。管理者为项目选择来源和交付规则，平台固化本次运行的输入，执行端按授权工作，发布服务根据制品证据决定哪些版本可以进入套件源。

| 开发时要回答的问题 | 从哪里开始 |
| --- | --- |
| 谁接请求、谁真正运行代码、数据放在哪里 | [系统边界与部署拓扑](#系统边界与部署拓扑) · [仓库结构与模块依赖](#仓库结构与模块依赖) |
| 谁决定工具版本、谁下载镜像 | [工具目录与拉取权限](#工具目录与拉取权限) · [镜像站登记与启用时序](automatic-build.md#镜像站登记与启用时序) |
| 修改一个上游项目，会改变哪些运行 | [项目与运行的关系](#项目与运行的关系) · [流水线快照](workflow-design.md#修订与运行快照) |
| 队列里明明有任务，为什么还没开工 | [调度设计](scheduling-design.md) · [Worker 生命周期](worker-design.md) |
| 构建成功后，设备为什么仍看不到新版本 | [发布时序](#一次发布经过哪些组件) · [发布条件](#从构建结果到正式发布) · [故障恢复](#故障边界与恢复依据) |

## 系统边界与部署拓扑

典型部署包含一个 Spring Boot 服务、一份 SQLite 数据库和制品存储。工作台在浏览器内运行。受管构建主机另有常驻的池管理进程，平台按负载决定实际执行进程数量。它们可以部署在同一台机器，也可以分开。下图按职责划分进程，箭头表示请求发起方或数据写入方。

```mermaid
flowchart TB
    Browser["浏览器 · 管理员与项目成员"]
    External["外部触发方"]
    subgraph Platform["平台服务 · Spring Boot"]
        Access["会话、项目授权与 API"]
        Flow["上游检测、定时调度与流程编排"]
        Tasks["构建队列、实例策略与租约"]
        Store["制品检查、审批与发布"]
        Repo["网页目录与 DSM 套件源"]
        Device["设备管理与验收记录"]
        Access --> Flow
        Flow --> Tasks
        Flow --> Store
        Tasks --> Store
        Store --> Repo
        Flow --> Device
    end
    Browser --> Access
    External -->|"项目 Webhook"| Access
    Flow -->|"版本、源码与工具声明"| Upstream["Git、发行站和工具目录"]
    subgraph Host["受管构建主机"]
        Pool["常驻池管理器"] -->|"创建、排空和回收"| Worker["零个或多个 Worker 进程"]
        Worker --> Sandbox["任务工作区与隔离容器"]
    end
    Pool -->|"状态同步与实例身份申请"| Tasks
    Worker -->|"预检、领取、续租与回传"| Tasks
    Worker -->|"固定提交、镜像和依赖"| Upstream
    Tasks --> DB[("SQLite · 状态与元数据")]
    Flow --> DB
    Store --> DB
    Store --> Files[("制品、归档与文件证据")]
    Agent["已配对的 NAS Agent"] -->|"心跳与清单"| Device
    DSM["DSM 套件中心"] -->|"查询与下载"| Repo
    Repo --> Files
    Repo --> Sources["启用的第三方源"]
```

- **平台服务**持有当前配置、运行状态和审批记录。工作台关闭后，后端仍可检测版本、推进已入队运行、接收心跳和处理通知。页面刷新间隔只影响浏览器重新读取数据的频率。
- **Worker** 是领取单个任务并回报结果的执行进程。池管理器常驻，执行进程可以缩至零。扩容不会创建新的物理主机。一个执行进程可以先后领取不同项目的任务，某一步启动的构建容器与该进程分开计数。独立执行器和受管池的区别见 [Worker 设计](worker-design.md)。
- **NAS Agent** 采集设备信息。发布到套件源、主动下发设备操作、Agent 清单同步是三条独立路径。发布成功只改变可供查询的内容，设备侧安装结果需要单独验证。
- **持久状态**集中在 SQLite 和磁盘。执行端可以横向增加，数据库写入仍按 SQLite 的写锁协调。设计和测试以单个平台服务为起点，不能仅凭运行领取使用条件更新就推定多副本可安全共享数据目录。

## 仓库结构与模块依赖

| 路径 | 职责与主要入口 | 怎样扩展 |
| --- | --- | --- |
| [web/src](../../web/src/) | `pages` 组织页面，`components` 负责交互，`api` 声明请求和响应，`utils` 处理共享逻辑 | 新字段同时更新 API 类型、编辑校验、只读展示和旧响应缺省行为 |
| [server/src/main/java/com/morningtider/spk](../../server/src/main/java/com/morningtider/spk/) | 按业务模块组织。`auth`、`projectaccess` 控制身份与项目范围，`upstream` 管版本及编排，`build` 管配方和执行权 | 先定位拥有该状态的业务服务，跨模块调用明确的服务接口，保留事务边界 |
| 同一服务中的交付模块 | `artifact` 保存制品，`verification`、`acceptance`、`device` 提供验证和设备能力，`repository` 选择供给版本，`source` 管第三方源 | 变更交付条件时同时核对创建、重试、审批、重新发布和下载接口 |
| [server/src/main/resources](../../server/src/main/resources/) | `application.yaml`、表结构、Mapper XML 及随平台发行的设备资源 | SQL 变更要兼容旧库，检查首次启动和旧数据升级。随包脚本的版本与平台发行物保持一致 |
| [worker/sspks](../../worker/sspks/) | `runtime` 管进程与租约，`sources` 获取固定输入，`build` 执行步骤，`packaging`、`upgrade`、`acceptance` 处理交付与检查 | 新增运行文件要更新 [runtime.list](../../worker/runtime.list)。变更执行协议同时修改服务端的领取条件 |
| [deploy](../../deploy/README.md) 与 [tools](../../tools/) | [deploy.sh](../../deploy/deploy.sh) 是部署入口，平台相关实现位于各子目录。[check.sh](../../tools/check.sh) 汇总开发检查 | 从公共入口验证交付清单，避免引入绕过校验的第二套部署步骤 |
| [examples](../../examples/README.md) 与 [docs](../README.md) | 可复用配置、用户操作、设计和验证依据 | 具体项目的声明保留在项目侧，样例不参与平台运行时分派 |

以工作台的一次保存为例，`pages/components → api → controller → service/impl → mapper → SQLite`。请求模型在服务端转成业务 DTO，Mapper 处理持久化实体，控制器将结果转换为响应对象。接口和包结构约定见[工程规范](../../AGENTS.md)。后台调度和 HTTP 请求可进入相同业务服务，鉴权后的项目范围、状态前置条件和幂等逻辑需要覆盖两条调用路径。

## 项目与运行的关系

项目保存长期的来源与策略。流水线定义说明何时执行哪些动作，构建配方修订说明某项构建使用哪些执行器、镜像和命令。运行快照将一次触发、输入和选中的修订联系起来。同一上游版本可以被不同入口处理，调查时不能只按版本号查找。

```mermaid
flowchart LR
    Project["项目 projectId"] --> Definition["当前流水线 revision"]
    Project --> Recipe["已审批的构建修订"]
    Definition --> Entry["入口及根节点"]
    Entry --> Run["运行 runId"]
    Candidate["固定提交或附件"] --> Run
    Run --> Node["运行内节点 nodeId"]
    Node -->|"构建类节点"| Task["任务 buildId"]
    Recipe -->|"pipeline_revision_id"| Task
    Task --> Attempt["每次领取 attemptId"]
    Task -->|"回传 SPK"| Artifact["制品 artifactId"]
    Node -->|"导入成品"| Artifact
    Artifact --> Evidence["验证与审批证据"]
    Artifact --> Event["发布事件"]
```

图中连线表示业务关联。有些关联记录在 JSON 快照内。`nodeId` 只在所属执行图内唯一，编辑器里的显示名称也可能重复。脚本或应用构建可以只产生文件或应用归档。矩阵和子流程可能产生多个任务或制品，排障时以各节点及其子运行记录为准。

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

### 身份与信任边界

| 请求方 | 进入平台的方式 | 必须保留的边界 |
| --- | --- | --- |
| 浏览器 | 工作台会话及 CSRF 令牌 | 管理接口默认要求 `ADMIN`。成员在 `/api/account/` 下的项目空间、审批等入口还要经过具体对象授权。新增写接口应检查未登录、普通成员和跨项目访问 |
| 外部自动化 | [项目触发器](../../server/src/main/java/com/morningtider/spk/upstream/controller/UpstreamWorkflowTriggerController.java)接收 Bearer 令牌与事件标识 | `/api/public/` 可在没有工作台会话的情况下访问。触发器在业务层核验项目令牌，重复投递要复用事件标识。该令牌不授予管理权限 |
| 池管理器 | `POOL_MANAGER` 访问 `/api/worker/builds/pool` 和 `/pool/provision` | 负责对账和申请实例凭证。实例管理权限不含领取和提交构建任务的权限 |
| Worker | `WORKER` 访问预检、领取和指定任务的执行接口 | 领取返回的任务上下文与有效租约共同约束回传。执行账号不授予发布资格，私有来源授权按任务取用 |
| 上游、镜像和节点脚本 | 经管理员允许的来源和已选配置进入构建 | 固定提交、校验文件与镜像摘要。工具目录选源、镜像下载和 Git 访问分别授权，Docker 加速源不能据此取得版本目录选择权 |
| DSM 客户端 | `/repository` 与目录返回的下载地址 | 正式目录按设备筛选。验收和渠道链接另有访问条件，不能向日志或公共页面暴露带访问令牌的地址 |

从上游下载的文件可能携带命令和路径。检测阶段只应读取声明、版本和布局。需要执行脚本时，沿构建任务协议进入受控执行环境。变更执行器、挂载、网络或凭证注入时，检查普通脚本、构建步骤及 BuildKit 各自的运行边界，详见 [Worker 设计](worker-design.md)与[项目权限](../projects/project-access.md)。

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

### 从新提交追到 DSM 查询

下面选取一条源码构建、人工审批、正式发布的路径。两个构建任务可以由不同实例领取。图中省略了轮询、续租和传输重试，完整的等待与写回见[流水线时序](workflow-design.md#一次运行如何推进)。

```mermaid
sequenceDiagram
    participant U as 上游
    participant P as 平台编排
    participant Q as 构建队列与存储
    participant W as Worker
    participant A as 审批人
    participant R as 发布与目录
    participant D as DSM
    P->>U: 检查版本并固定提交
    U-->>P: 版本、提交与附件
    P->>P: 复核工具声明并保存运行快照
    P->>Q: 创建应用构建任务
    W->>Q: 领取可执行任务
    Q-->>W: 指定修订、提交和租约
    W->>Q: 回传应用归档
    P->>Q: 将归档引用绑定到组包任务
    W->>Q: 领取组包任务
    W->>Q: 回传 SPK 和构建证据
    Q-->>P: 草稿 ID
    P->>P: 校验文件、兼容性和要求的验收证据
    P-->>A: 等待审批
    A->>P: 记录对该草稿的决定
    alt 同意且发布条件仍然成立
        P->>R: 再检查证据并提交发布事务
        D->>R: 携机型、架构和 DSM 版本查询
        R-->>D: 符合条件的目录条目及下载地址
    else 拒绝或证据失效
        P->>P: 记录决定或失败原因，不发布该草稿
    end
```

## 从页面找到实现

前端入口为 [App.vue](../../web/src/App.vue)。`/#admin` 切换到[工作台](../../web/src/pages/AdminPage.vue)，菜单和登录状态在这里维护。后端从 [PlatformApplication](../../server/src/main/java/com/morningtider/spk/PlatformApplication.java) 启动。普通 JSON 接口遵循[统一响应约定](../../AGENTS.md)。

| 范围 | 前端或请求入口 | 后端实现 |
| --- | --- | --- |
| 注册、会话与权限 | [请求封装](../../web/src/api/request.ts) | [auth](../../server/src/main/java/com/morningtider/spk/auth/) |
| 项目、资源和 GitHub 查询 | [上游资源](../../web/src/pages/UpstreamResourcesPage.vue) | [版本服务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GithubUpstreamVersionService.java) · [凭证](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitCredentialServiceImpl.java) |
| 画布、触发和执行 | [流水线](../../web/src/pages/AdminWorkflowPage.vue) · [调度](../../web/src/pages/AdminSchedulesPage.vue) | [图校验](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java) · [调度](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowScheduling.java) · [运行](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java) |
| Docker 版本目录 | [工具目录面板](../../web/src/components/ToolchainDirectoryPanel.vue) · [查询接口](../../web/src/api/toolchainResolution.ts) | [目录管理](../../server/src/main/java/com/morningtider/spk/build/controller/ToolchainSourceController.java) · [站点维护](../../server/src/main/java/com/morningtider/spk/build/service/impl/ToolchainMirrorServiceImpl.java) · [选源与核验](../../server/src/main/java/com/morningtider/spk/build/toolchain/MirrorCatalog.java) |
| 任务与执行端协议 | [运行监控](../../web/src/pages/AdminWorkflowMonitorPage.vue) · [日志检索](../../web/src/pages/AdminWorkflowLogsPage.vue) | [任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) · [Worker 接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java) |
| SPK 检查、存储与状态 | [安装包列表](../../web/src/pages/AdminPackagesPage.vue) · [版本详情](../../web/src/components/PackageVersionDialog.vue) | [包存储](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java) · [兼容性](../../server/src/main/java/com/morningtider/spk/artifact/support/DsmCompatibility.java) |
| DSM 目录与保留策略 | [目录入口](../../server/src/main/java/com/morningtider/spk/repository/controller/DsmRepositoryController.java) | [正式源](../../server/src/main/java/com/morningtider/spk/repository/service/impl/DsmRepositoryServiceImpl.java) · [分类](../../server/src/main/java/com/morningtider/spk/repository/dto/DsmCategoryDto.java) · [清理](../../server/src/main/java/com/morningtider/spk/repository/service/impl/RepositoryRetentionServiceImpl.java) |
| 第三方源 | [第三方套件源](../../web/src/components/ExternalCatalogPanel.vue) | [source](../../server/src/main/java/com/morningtider/spk/source/) · [实时读取](../../server/src/main/java/com/morningtider/spk/source/component/LiveDirectoryReader.java) |
| NAS Agent 配置和采集脚本维护 | [设备详情](../../web/src/components/DeviceAgentPanel.vue) | [设备模块](../../server/src/main/java/com/morningtider/spk/device/) · [受管目录与脚本](../../server/src/main/resources/device/) |
| 系统设置与外部集成 | [系统设置](../../web/src/components/PlatformSettingsPanel.vue) | [platform](../../server/src/main/java/com/morningtider/spk/platform/) · [ai](../../server/src/main/java/com/morningtider/spk/ai/) · [mcp](../../server/src/main/java/com/morningtider/spk/mcp/) |

### 工具目录与拉取权限

管理员在「构建配置 → 构建环境 → 工具目录 → 配置版本目录」新增镜像站。平台保存候选地址，核验通过并启用后，后续目录查询才会向该站点请求版本和镜像摘要。登记与切换均无需重启。现有部署通过 `SPK_TOOLCHAIN_MIRRORS` 提供的站点仍可选择，工作台不能覆盖部署端维护的地址。

[平台目录查询](../../server/src/main/java/com/morningtider/spk/build/toolchain/RegistryIndex.java)使用模板对应的仓库和目标架构，工作台新增的站点只允许公网 HTTPS 直连。[Worker 租约](../../server/src/main/java/com/morningtider/spk/build/component/WorkerRoutePolicy.java)只传递本次任务需要的出口标识。平台登记的地址不会进入 Worker 拉取授权。若版本预览成功而下载失败，应检查目标 Worker 的部署授权、Docker 配置和固定摘要。详见[目录登记与核验](../operations/network.md#二核验并切换版本目录)。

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
| 流程定义与运行状态 | `upstream_workflows`、`upstream_workflow_entries`、`upstream_workflow_runs`、`upstream_workflow_runtime` |
| 可复用节点模板、脚本类型与端口 | `upstream_workflow_node_templates`、`upstream_workflow_node_runtimes`、`upstream_workflow_node_contracts` |
| 工具目录候选、选源、匹配缓存和配方锁定 | `spk_toolchain_mirrors`、`spk_toolchain_origin`、`spk_toolchain_cache`、`spk_build_stage_toolchains` |
| 构建修订、任务、尝试日志 | `spk_build_pipeline_revisions`、`spk_build_tasks`、`spk_build_attempt_logs` |
| 池策略、实例和伸缩事件 | `spk_worker_pools`、`spk_worker_instances`、`spk_worker_pool_events` |
| 发布与实机证据 | `spk_artifacts`、`spk_publication_events`、`spk_runtime_checks` |
| DSM 分类、保留策略与升级规则 | `spk_dsm_categories`、`spk_package_retention`、`spk_build_upgrade_policies` |
| 第三方源与解析配置 | `spk_external_sources`、`spk_external_feeds`、`spk_external_feed_adapters` |

[目录选源记录](../../server/src/main/resources/mapper/build/ToolchainOriginMapper.xml)和站点记录分开保存。`spk_toolchain_mirrors` 保存管理员新增的域名、下载域名、修订和最近修改人。`spk_toolchain_origin` 只保存当前选择及其变更信息，选择值有三种形式。

| `selection` | 如何定位目录 |
| --- | --- |
| `@official` | 使用官方目录 |
| `@managed:edge` | 在平台站点表按 `edge` 查找。接口和页面使用标识 `edge` 与修订，前缀只用于持久化 |
| `edge` | 按标识查找部署登记的地址，沿用已有站点配置 |

尚无选源记录时使用部署默认值 `SPK_TOOLCHAIN_DEFAULT_SOURCE`，未指定则使用官方目录。回退到只认识部署标识的程序前，先在工作台恢复官方目录。站点修订冲突和在途核验的处理见[镜像站登记与启用时序](automatic-build.md#镜像站登记与启用时序)。

表用途和字段含义以中文保存在 SQLite 的 `spk_schema_comments` 表中。表说明的 `column_name` 为空字符串。支持 SQL 查询的数据库工具均可读取。下面的只读查询显示安装包表的说明。

```sql
SELECT column_name, description
FROM spk_schema_comments
WHERE table_name = 'spk_artifacts'
ORDER BY column_name;
```

### 用运行标识核对数据库

以下查询用于只读排障。`:run_id` 和 `:task_id` 是绑定参数。第一条展开该运行已经持久化的节点，第二条通过任务查询每次领取及其排队耗时。刚入队、尚未写入节点快照的运行仍保留一行，此时节点列为空。

```sql
SELECT r.id, r.revision, r.state, r.available_at,
       n.key AS node_id,
       json_extract(n.value, '$.state') AS node_state,
       json_extract(n.value, '$.buildId') AS task_id,
       json_extract(n.value, '$.artifactId') AS artifact_id
FROM upstream_workflow_runs AS r
LEFT JOIN upstream_workflow_runtime AS rt ON rt.run_id = r.id
LEFT JOIN json_each(rt.nodes_json) AS n ON 1 = 1
WHERE r.id = :run_id;

SELECT t.id, t.pipeline_revision_id, t.state, t.artifact_id,
       c.attempt_id, c.claimed_at, c.queue_millis
FROM spk_build_tasks AS t
LEFT JOIN spk_build_attempt_claims AS c ON c.task_id = t.id
WHERE t.id = :task_id
ORDER BY c.claimed_at;
```

如果查到已有制品，再按 `spk_publication_events.artifact_id` 核对状态变化和操作者。没有任务引用时，先看节点类型、前置条件和审批等待。没有领取记录时，优先查任务状态及 Worker 的版本、目标架构、资源预检与租约。运维导出只取所需列，避免把完整候选快照、参数或脚本日志带出授权范围。

## 从构建结果到正式发布

以下以 Worker 回传正式 SPK 为例。应用归档、脚本输出和试构建有各自的保存路径，任务成功也可能没有可发布的 SPK。

1. **准备并核对文件。** [构建任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java)在结果写事务前暂存 SPK，读取包信息并计算摘要。按任务要求核对已批准的 INFO、升级演练和原生部署约束。这样大文件传输期间无需一直持有数据库写锁。
2. **确认结果归属。** 在事务内按任务 ID、`RUNNING` 状态、租约 ID 和有效期更新任务。若同一租约已有终态，重复回传可读回原结果。其他失效租约不能把自己的产物挂到新一次尝试上。
3. **关联文件与制品。** [包存储服务](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java)的 `storePrepared` 以套件 ID、版本、架构作为唯一组合。允许复用的同摘要记录沿用原 ID，摘要冲突拒绝覆盖。新包保存为 `DRAFT`，记录来源，并在存储目录内以原子移动生成 `<制品 ID>.spk`。任务和制品的关联在同一事务提交。若事务回滚，回调尝试删除已移动的文件。
4. **批准与发布。** 常规路径为 `DRAFT → APPROVED → PUBLISHED`。发布时重新检查文件快照、来源、签名和依赖，并按配置核对升级、验收和多架构证据。状态更新要求旧状态仍然匹配，同时写入发布事件。下架进入 `UNLISTED`，通过检查后可重新发布。撤回进入 `WITHDRAWN`，再次发布前需要重新批准。
5. **为设备选版本。** [正式源服务](../../server/src/main/java/com/morningtider/spk/repository/service/impl/DsmRepositoryServiceImpl.java)的 `catalog` 按[供源规则](../../server/src/main/java/com/morningtider/spk/repository/support/DsmSupplyPolicy.java)为每个套件选取目标设备可用的最新本地版本，再补入没有同 ID 本地候选的外部条目。验收目录单独检查指定文件。设备看到验收包不代表正式目录已经更新。

### 受限草稿的入库与后续检查

[管理员直传](../platform/source-policy.md#保留流水线限制并上传新草稿)沿用 `POST /api/admin/packages`。服务端根据实际入口生成来源，客户端不能指定来源。受限草稿沿用 `DRAFT` 状态，能否用于后续操作由首次入库凭据和当前策略决定。

1. `storePrepared` 按套件 ID、版本和架构查重。[来源服务](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/SpkSourceServiceImpl.java)只在 `requireWorkflowBuild` 和 `allowManualDraftUpload` 同时开启时受理直传例外。必须是未受套件 ID 规则保护的新草稿，首次来源和触发方式均为 `MANUAL`，且没有关联项目、运行和任务。随目录上传的触发方式为 `LOCAL_UPLOAD`，手动启动流水线组包的来源为 `BUILD`，两者都沿用各自的来源检查。
2. 来源服务在入库事务内记录首次来源并返回 `Intake.RESTRICTED_DRAFT`。存储服务移动文件后仍校验文件内容，跳过自动签发。已有同版同架构的记录不能使用这项例外。重复提交仍核对首次来源，失败时回滚本次入库，保留原记录。
3. 补签、验收、审批、发布和回退按当前策略复核来源。上传标记、后续成功任务和重复提交都不能代替流水线构建凭据。保留原文件时可按下文申请制品级授权。需要流水线构建凭据时仍须从允许的项目构建新版本。

### 可信导入的授权与复核

[操作手册](../platform/trusted-import.md)说明怎样核对独立摘要、选择有效目标和处理失败。实现里有两套分开的状态。[可信导入申请](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/TrustedImportServiceImpl.java)的 `APPROVED` 只给一份制品授予来源资格。安装包仍按 `spk_artifacts.state` 接受签名、审批、发布与下架检查。两者不会相互推进。

```mermaid
sequenceDiagram
    actor Admin as 管理员
    participant API as 可信导入服务
    participant DB as SQLite
    participant Local as 平台隔离验收工具
    Admin->>API: 选择制品，提交来源、独立摘要、设备目标
    API->>DB: 核对来源策略和设备清单，原子登记 RUNNING
    API-->>Admin: 返回当前申请，后续按制品 ID 刷新
    API->>API: 复核存储文件、INFO、目标和运行依赖
    API->>Local: 传入本地文件、摘要、强制验收策略和受信参数
    Local-->>API: 返回报告范围、状态与检查结果
    alt 报告完整通过且复查通过
        API->>DB: 仅更新未过期的最新申请为 VERIFIED
        Admin->>API: 确认批准，提交申请 ID
        API->>API: 重新检查文件、目标、依赖及策略
        API->>DB: 条件更新为 APPROVED，记录审核人
    else 预检、工具或复查失败
        API->>DB: 保留 FAILED、原因及已有检查项
    end
```

[管理接口](../../server/src/main/java/com/morningtider/spk/artifact/controller/TrustedImportController.java)共用前缀 `/api/admin/packages/{id}/trusted-import`，其中 `id` 是制品 ID。仅允许管理员访问，写请求还需 CSRF 令牌。

| 请求 | 输入与服务端约束 |
| --- | --- |
| `GET` | 返回 `enabled`、`eligible`、`reason`、`targets`、`current` 及最多 20 条 `history`。历史含当前申请，由新到旧排列 |
| `POST /verify` | 提交 `source`、`sha256`、`model`、`arch`、`firmware`、`confirmed=true`。来源地址最多 1024 字符，仅作出处记录。HTTP 200 表示已受理，轮询读取结果 |
| `POST /approve` | 仅接受最新 `VERIFIED` 记录的 `reviewId` 和 `confirmed=true`。复核失败时保留原记录，客户端不能提交替代报告 |
| `POST /revoke` | 提交最新已授权申请的 `reviewId` 和 `confirmed=true`。制品处于 `PUBLISHED` 时拒绝撤销。撤销后保留核验和审核信息 |

**谁可以申请。** 来源策略须同时启用 `requireWorkflowBuild`、`allowManualDraftUpload` 和 `allowTrustedImports`。逐包授权不能覆盖套件 ID 白名单。首次申请只接受手动上传的 `DRAFT`。无首次凭据的旧包须有 `manual_upload` 标记，且没有成功构建任务关联。已有申请的制品还可在 `APPROVED`、`UNLISTED`、`WITHDRAWN` 状态重新核验。上一条申请须已失败、已撤销或已失效。

**哪些证据要复核。** 申请绑定制品 ID、套件 ID、版本、制品架构、SHA-256、目标三元组、来源策略版本及隔离验收策略指纹。执行前、报告通过后和授权时，`verifyUnsignedFile` 只在服务端复核文件并提供快照，`DsmCompatibility.matches` 和 `evaluateVerified` 对照当前有效目标检查兼容性与依赖。这样可以在补签之前完成核验，同时保留下载和设备验收的验签要求。

**如何判断通过。** [验收服务](../../server/src/main/java/com/morningtider/spk/verification/service/impl/VerificationServiceImpl.java)使用 `mode=REQUIRED`、`ai=false`，策略和已批准的受管参数快照一起计算指纹。未配置受管参数时快照为 `null`。工具的可执行路径和临时工作目录由服务端控制。工具须校验报告与文件身份、退出码和运行检查一致。可信导入只接受非空、逐项通过的 `PASSED` 报告，范围限 `REPLAY` 或 `CROSS`。验收结果写入申请，不写流水线报告。

**何时失效。** [申请记录](../../server/src/main/resources/mapper/artifact/TrustedImportMapper.xml)用 `seq` 确定最新申请，写入时检查上一条申请 ID、策略版本和在途名额。平台一次受理一份可信导入，与项目手动验收共享两个工具并发名额。等待工具时不占用 SQLite 事务。运行超过 20 分钟，迟到的回执不能写回。读取时将超时任务、凭据不符的已核验或已授权记录、目标已不在有效清单中的待审核记录显示为 `STALE`。审批需要新鲜的目标快照，已完成的来源授权不靠设备心跳续期。

**哪些操作可使用授权。** `requireOriginAllowed` 在没有关联运行时检查最新授权、制品身份、规则指纹和当前来源策略。重新保存策略即使值相同也会递增版本，旧授权失效。流水线和重复入库仍复核首次来源。撤销只改变申请状态，不改变文件、首次来源、现有签名或制品状态。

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

- 在 `server` 运行 `mvn -Dtest=SpkSourcePolicyTest,SpkSigningTest test`，核对旧配置、管理员直传、重复入库、套件白名单、签名和发布限制。在 `web` 运行 `node --test tests/spkSources.test.mjs tests/signing.test.mjs`，核对上传选项、策略保存和补签条件。
- 在 `server` 运行 `mvn -Dtest=TrustedImportTest,VerificationToolTest test`。前者用临时 SQLite、真实 SPK 和模拟验收服务验证权限、重放、超时、策略失效和撤销，后者用临时 Python 程序检查隔离工具交互和报告校验。在 `web` 运行 `node --test tests/trustedImport.test.mjs` 核对请求契约。这些测试不证明某个实际套件已经通过容器或 DSM 实机验收。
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

# 流水线设计与故障恢复

[开发手册](README.md) · [平台架构](architecture.md) · [调度设计](scheduling-design.md) · [Worker 设计](worker-design.md) · [项目接入](../projects/usage.md) · [节点配置](../projects/configuration.md)

排查一次发布时，先确定运行 ID，再按节点 ID 找到对应的构建、尝试和制品。一次运行可以包含多个构建任务，同一个构建可以有多次尝试。运行摘要只展示部分关联信息，排查分支和矩阵时应读取每个节点的状态。

| 要做的事 | 推荐读法 |
| --- | --- |
| 理解一条源码发布链 | [运行模型](#运行模型) → [一次运行如何推进](#一次运行如何推进) → [验收与发布边界](#验收与发布边界) |
| 接入新项目或复用节点 | [节点契约](#节点契约) → [节点清单](#节点清单) → [开发示例](#开发一个可复用的脚本节点) |
| 排查卡住、重复执行或重试失败 | [状态持久化](#节点状态与持久化) → [并发与恢复](#并发幂等与恢复) → [重试边界](#哪些失败可以重试) |
| 扩展平台内置能力 | [扩展步骤](#新增内置节点时的改动顺序) → [回归入口](#修改后如何验证) |

## 运行模型

平台将流水线保存为有向无环图。服务端负责推进依赖和控制发布，Worker 领取具体构建任务。编排服务每轮只推进一个到期节点，然后持久化结果。长时间构建、人工决定和设备验收可以跨轮次等待，平台恢复时能从已保存的节点状态继续。

```mermaid
flowchart TD
    Edit[编辑节点、输入与条件] --> Compile[编译依赖图并保存修订]
    Compile --> Queue[入口选定根节点并生成运行快照]
    Queue --> Claim[领取一条到期运行]
    Claim --> Next{本轮可执行节点}
    Next -->|构建或脚本| Build[提交构建或查询已有任务]
    Build -.-> Worker[Worker 领取与回传]
    Next -->|流程控制| Control[条件、合并、调用子流程]
    Next -->|发布链路| Release[核对验收、审批或发布条件]
    Build --> Save[保存每个节点的状态和输出]
    Control --> Save
    Release --> Save
    Save -->|仍有待推进节点| Claim
    Save -->|没有可推进节点| Done[按失败节点判定运行结果]
```

图中的回边表示服务端再次领取运行。用户定义的节点不能通过环形连线重复执行。需要循环时使用受限的子流程调用或迭代节点。

| 对象 | 存储位置 | 责任 |
| --- | --- | --- |
| 当前流程定义 | `upstream_workflows` | 项目当前生效的节点配置、修订和定时开关 |
| 触发入口 | `upstream_workflow_entries` | 入口 ID、根节点集合、触发方式和规则 |
| 一次运行 | `upstream_workflow_runs` | 修订、执行图、来源快照、整次运行状态与下次可领取时间 |
| 节点运行状态 | `upstream_workflow_runtime.nodes_json` | 按节点 ID 保存状态、尝试次数、选中入线、输出、构建和制品引用 |
| 计时与取消 | `upstream_workflow_run_timing`、`upstream_workflow_cancellations` | 区分运行时间、审批等待、取消申请和取消完成 |

对应实现见[数据表](../../server/src/main/resources/db/schema.sql)、[节点模型](../../server/src/main/java/com/morningtider/spk/upstream/dto/UpstreamWorkflowDto.java)和[运行状态存储](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowStateStore.java)。

### 一次运行如何推进

以下追踪一条 `RESOURCE(GIT) → BUILD_APPLICATION → PACKAGE_SPK → VERIFY_SPK → APPROVAL → PUBLISH` 链。它使用已审批的构建配方，审批节点采用人工决定，未要求设备验收。若项目要求实机证据，需要把 `DEVICE_ACCEPTANCE` 接在已校验的来源后，满足对应的审批与发布条件。

```mermaid
sequenceDiagram
    participant I as 工作台或触发入口
    participant Q as WorkflowQueueing
    participant S as SQLite
    participant E as WorkflowExecution
    participant B as 构建任务服务
    participant W as Worker
    I->>Q: 提交来源候选与入口
    Q->>Q: 固定提交并复核自动工具链
    Q->>S: 按运行 ID 写入快照和 QUEUED
    Q-->>I: 返回创建或复用的运行 ID
    loop 每轮最多推进一个到期节点
        E->>S: 条件领取运行并读取节点进度
        S-->>E: 运行快照、已有节点结果
        alt 首次推进应用构建或组包
            E->>B: 提交固定修订和已解析输入
            B-->>E: buildId
            E->>S: 保存任务引用及下次查询时间
            W->>B: 按能力领取任务并续租
            W->>B: 交回应用归档或 SPK
        else 已有任务引用
            E->>B: 按 buildId 查询进度
            B-->>E: 等待、失败或产物引用
            E->>S: 保存节点状态并重算可执行集合
        else 需要人工审批
            E->>S: 保存 WAITING 和草稿引用
            I->>S: 经审批服务校验并记录决定
        else 校验或发布
            E->>E: 核对同一制品及最新证据
            E->>S: 条件写回节点与运行结果
        end
    end
    I->>S: 经查询服务读取运行及所有节点
```

图中 SQLite 是服务端持久化的简写。浏览器通过 [Workflow API](../../server/src/main/java/com/morningtider/spk/upstream/controller/UpstreamWorkflowController.java) 提交决定、查询进度，不直接连接数据库。上游检测已在入队前完成。初始化时 `RESOURCE(GIT)` 或兼容节点 `DETECT` 从来源快照恢复输出，避免每个下游步骤重新查询可变的分支头。

[后台轮询入口](../../server/src/main/java/com/morningtider/spk/upstream/scheduling/UpstreamWorkflowRunner.java)启用时，首次执行延迟 5 秒。运行推进、通知投递分别在上一轮完成后等待 3 秒，工作区周期调度和日历调度分别等待 5 秒。四个定时任务共享一个四线程执行器。单轮执行只选一条到期运行，线程数不能用来推导同时构建的任务数。页面改成每两秒刷新也不会加快编排、任务心跳或资源采样。

## 批量登记与监控转换

[批量接入页面](../../web/src/components/MonitorBatch.vue)先校验整份公开清单，再读取已有项目，按仓库地址去重。确认后，[客户端](../../web/src/api/monitorBatch.ts)按行调用以下接口。路径以 `/api/admin/upstream/projects` 为前缀。

| 请求 | 生效范围与失败处理 |
| --- | --- |
| `POST /monitor` | 单个事务创建项目和每小时日历，流程只有 `RESOURCE(GIT)`。仓库已登记时返回 `0030083`，工作台跳过该行 |
| `POST /{id}/candidate` | 立即检测并取得提交。此时项目和调度已保存，检测失败仍保留 |
| `POST /{id}/analysis?commitSha=…` | 按固定提交分析入口。批量分析不传请求体，Compose 预览可传公开参数数组。客户端核对响应中的提交，失败时用已登记的项目 ID 重新检测 |

批次内各行独立提交。监控节点只输出版本快照，不下载发行附件、构建或发布。当前批次重试只处理未完成的行。重新预览会按现有项目列表去重。

[接入设置](../../web/src/components/ProjectAutomation.vue)使用 `POST /{id}/workflow/initialize`。只有尚无修订的项目或符合 [`isMonitorOnly`](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java) 的检测预设允许初始化。后者须有日历、无额外入口，且去掉画布位置后只有预设的 Git 资源节点。服务端同时核对 `expectedRevision` 和最近检测的 `commitSha`。转换时保留原日历及版本筛选条件。重复初始化或修订冲突返回 `0030080`，候选改变返回 `0030007`。

**审批默认值由调用入口决定。** 工作台转换已有监控时默认发送 `approvalMode: "MANUAL"`，源码构建和成品附件均需明确确认。新项目快速接入默认自动审批。[服务端](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)为兼容旧客户端，将省略该字段的请求按 `AUTO` 处理。初始化接口仅支持 `MANUAL` 和 `AUTO`。套件被锁定、受保护或已暂停自动发布时，两种模式都拒绝初始化，返回 `0030084`。

[初始化事务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/UpstreamWorkflowServiceImpl.java)包含适用的配方审批、保存启用的流程和按 `startNow` 选项首次入队。工作台提交 `startNow: true`。选择人工审批时，首次及后续运行通过校验后停在 `APPROVAL`，节点和运行均为 `WAITING`，制品保持 `DRAFT`。两种审批模式生成的 `PUBLISH` 都只接受审批通过的 `TRUE` 分支。

## 修订与运行快照

[保存定义](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)时，客户端携带的修订与当前记录不符会被拒绝。服务端忽略画布位置比较步骤。仅调整位置、日历或启停定时检查时可以沿用修订，改变步骤语义则生成新修订。多个入口可以共用一份定义，指定入口只能选择无前置依赖的根节点。

[入队](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowQueueing.java)时固定来源类型、引用、提交和排序后的附件列表，保存仓库地址、凭证引用、参数、触发入口、通知配置及实际执行步骤。满足条件时，工具链适配发生在写入运行快照之前。排查构建应读取该运行的步骤和配方修订，当前编辑器显示的配置可能已经变化。

快照有明确边界。它保留凭证 ID，不保存可供重放的凭证明文。构建与发布仍受当前资源、权限、文件完整性和策略约束。例如项目改为只允许原生应用后，校验阶段会检查安装包是否含容器配置。要使用修改后的步骤，应从新修订创建运行。重试旧节点会继续使用旧运行的图。

### 跟随已核验的 Release 资源

[资源检查](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/ResourceReleaseProbe.java)在写事务外读取正式发行信息并核验临时文件。保存前重新校对当前修订，避免并发编辑或删除后写回旧结果。检查时间和失败提示单独写入 `spk_upstream_resource_checks`，旧资源没有检查记录，继续固定取件。调度器每分钟扫描一次，串行处理最多 20 个距上次检查已满一小时的资源。

同一仓库、标签前缀和附件规则的连续跟踪修订共享 `series_id`。归档、关闭跟踪或更换规则后，已有绑定只能取到原序列最后一次核验通过的修订。新开启跟随必须选取当前修订。顶层运行入队时仅解析当前入口可达的跟随节点，将实际修订写入步骤快照，将节点、仓库、标签、附件规则和摘要写入 `entry.resourceInputs`。按变化触发时比较这些取件参数，避免改名导致重复运行。无跟随节点的旧快照和去重键保持兼容。

[已核验发行附件](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/ResourceReleaseCache.java)保存在服务端 `<platform.storage>/resource-releases`。`<sha256>.spk` 按内容去重，JSON 记录按仓库、标签、附件规则和摘要分别保存，包含提交、文件名、大小以及去掉查询串的来源地址。先原子写入已验证的文件，再发布来源记录，只有文件的中断写入不能单独作为取件依据。

新标签和包内数字版本都须递增。套件 ID 变化、Beta 包、同标签更换摘要时保留旧修订并报告失败。检查时若标签和摘要未变且本地副本有效，直接复用原修订。副本缺失或损坏时可重新下载并按原要求校验补齐。检查任务独立串行执行，上一批仍在运行时跳过本轮扫描。

[资源节点](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowResources.java)执行已跟踪资源的固定或跟随快照时，先按快照读取本地副本并复核来源记录、唯一附件、文件大小和摘要。没有对应副本时仅允许按原标签、规则和摘要回填。校验失败不能改用当前最新版本。上游删除附件后，完整副本仍可供原快照使用，需与数据库一起[单独备份和恢复](../operations/resources.md#保留已核验的发行附件)。

### 三类标识与工具链复核

| 对象 | 在哪里查 | 何时会变化 |
| --- | --- | --- |
| 流程定义修订 | `upstream_workflows.revision` 和运行中的 `revision` | 修改执行语义并保存。运行仍持有原有 `steps_json` |
| 构建配方修订 | 节点 `value` 或 `settings.variants` 中的修订，任务的 `pipeline_revision_id` | 保存新配方或自动复核派生新修订。旧修订保留原命令与工具锁 |
| 输入版本 | `candidate_json` 内的固定提交及附件，实际任务的 `commit_sha` | 同一标签可能重新指向另一个提交。入口是否接收这种变化由[版本跟踪策略](scheduling-design.md)决定 |

[入队适配器](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowAdaptation.java)收集该项目实际使用的构建修订，包含内联子图、架构变体和备用修订。对标记了自动匹配的已审批修订，按同一提交重新分析源码，在原工作目录定位相同模板。分析截断、提交不一致、目录或模板无法唯一定位时停止。没有固定提交时不会执行此次源码复核。

- 版本仍符合新声明时沿用原锁。公共工具链需要保留当前来源授权，版本不符时由 [ToolchainCatalog](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCatalog.java) 根据目标架构与版本约束重新匹配。
- 自动选中的无归档预设使用 `preset:<模板>` 标记。替换只接受唯一匹配的同架构、同执行器且无固定归档的预设，资源上限逐项取原审批与新预设中的较小值。服务端保存时复算锁。Worker 领取到固定镜像和额度，预设标记只用于平台复核。
- 手动固定的镜像、携带固定依赖归档的预设、旧版未记录自动来源的步骤保留原值。脚本和 BuildKit 的客户端工具锁由执行端核验。仅凭步骤显示名称无法推断所用编译环境。
- 需要换锁时，保存并审批派生修订，审批来源记为 `auto:<原修订 ID>`。本次快照中引用该修订的构建和组包同步改绑。失败时不要通过放宽版本范围、改用最新镜像或覆盖旧审批来绕过检查。详见[自动构建范围](automatic-build.md)。

## 节点契约

`Step` 描述一项配置，编译后的 `Binding` 增加来源、草稿和祖先集合，执行时的 `Slot` 保存一次运行中的节点进度。构建节点引用的配方里还有独立的 `stage`，例如编译、测试和收集文件。调整配方中的步骤顺序不会自动改变外层流程的条件和连线。

| 契约 | 关键字段 | 需要验证的内容 |
| --- | --- | --- |
| 身份与展示 | `id`、`kind`、`name`、`position` | 节点 ID 在图内唯一，使用 1 至 64 位字母、数字、下划线或短横线。显示名和坐标可以调整 |
| 前置关系 | `after`、`conditions`、`routing.predicates`、`routing.join` | 明确等待哪些节点、哪种结果激活边、如何汇合。条件中的引用先要通过图校验 |
| 制品归属 | `input`、`targetArchitecture`、`settings.checks` | `input` 在需要制品来源的节点上指向关联节点。编译器从图中追踪来源与草稿，普通字符串不能单独证明审批归属 |
| 值与文件 | `values.inputs`、`values.outputs`、`files.inputs`、`files.output` | 命名值绑定使用 `stepId` 和 `output`，文件输入绑定生产节点。只建立顺序依赖不会产生所需数据 |
| 执行参数 | `value`、`script`、`action`、`call`、`settings` | `value` 按类型解释为来源方式、构建修订、目标 DSM 等。脚本、连接、子图、备用修订和矩阵有各自的校验规则 |

结构化值的类型见 [BuildScriptValuesDto](../../server/src/main/java/com/morningtider/spk/build/dto/BuildScriptValuesDto.java)。脚本可以声明 `STRING`、`NUMBER`、`BOOLEAN` 和 `JSON` 输出。`RELEASE`、`ARCHIVE`、`SOURCE_ARCHIVE` 由平台节点产生，脚本可读取元数据，不能自行制造可信引用。普通数据也应通过声明的端口传递，解析任意日志文本容易把排障信息误当作结果。

## 依赖、条件和输出

[编译器](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java)接受 1–24 个节点，要求节点 ID 唯一、前置节点存在、图无环，来源检测节点最多一个。旧定义中所有步骤均未声明 ID 和前置关系时，按保存顺序补成串行链。编译同时解析制品来源、草稿归属和祖先关系，检查值与文件绑定。画布坐标不参与依赖判定。

[运行时](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowTransitions.java)根据入口选出的分支、前置状态和入线条件计算可执行集合。未选入口的独占分支标为 `SKIPPED`。默认成功边不会在审批明确拒绝时触发。完成边 `FINISHED` 接受成功或失败，跳过不算完成。条件表达式要求其来源节点先成功。

| 汇合方式 | 何时执行 | 容易误判的情形 |
| --- | --- | --- |
| 普通节点未设置汇合策略 | 每条入线均匹配 | 互斥分支无法同时满足默认要求 |
| 显式 `ANY` | 任何一条入线匹配即可 | 记录选中的一条入线，其他分支不会因此自动取消 |
| 显式 `ALL` | 所有前置节点都已结束，至少一条匹配，其余匹配或为未激活的可忽略分支 | 某个输入已绑定所需值、文件等数据时，不能忽略其缺失 |
| 旧版 `MERGE` 非 `ALL` | 等所有前置节点结束，再检查是否至少一条匹配 | 与显式 `ANY` 的启动时间不同 |

上表描述入线何时满足。进入可执行集合还要检查验收等待和发布阻断。对 `Kind.generic()` 判定之外的节点，运行时另外核对全部祖先已经成功，或祖先属于允许跳过的通用节点。即使 `ANY` 已经选中一条入线，失败的上游制品链也不能靠汇合条件绕过。`WAITING_APPROVAL` 可用于等待审批时触发提醒，提醒完成不改变审批决定。

例如条件为真时执行 A，为假时执行 B。汇合节点只需要确认选中的分支已经结束，可使用显式 `ALL`。如果它还绑定了 A 的输出，走 B 路径不会自动产生 A 的数据。应让两条路径分别提供可用输入，或将依赖 A 的操作放回 A 分支。

### 节点清单

下表覆盖服务端 `Kind` 的 33 个取值，包含历史修订和画布连线生成的运行表示。新画布把多类来源归入资源节点，把分支和循环的一部分配置放在线上。不要按照枚举直接生成菜单。

管理员可请求 `GET /api/admin/upstream/workflow-node-ports` 查询有固定端口的节点类型。该接口不会列出所有动态端口。以 [UpstreamWorkflowPorts.inputs / outputs](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowPorts.java) 结合实际 `Step` 为准，前端类型与调用见 [upstreamWorkflow.ts](../../web/src/api/upstreamWorkflow.ts)。

#### 资源、依赖和已有安装包

| 类型 | 输入与动作 | 输出及后续用途 |
| --- | --- | --- |
| `RESOURCE` | 按 `value` 选择 Git、发行附件、网站、目录、直接链接、已上传文件、源码或应用归档等 | Git 来源给出仓库、引用及可用的提交或发行信息。归档类提供 `archive`，本地应用还提供 `version`。成品包提供制品、套件、版本与摘要 |
| `ENVIRONMENT` | 将具名 NPM、Python、发行附件或其他归档依赖按名展开。输入名形如 `依赖名-字段名` | 每个依赖名输出一个 `ARCHIVE`，构建时按绑定取用。负责准备依赖，镜像和编译器版本由配方决定 |
| `RESOLVE_RELEASE` | 从 `repository` 和 `tag` 解析发行记录 | `release`，供指定附件或读取发行信息 |
| `READ_SOURCE_VALUE` | 固定仓库、提交、文件路径、解析格式与选择器 | `text` 字符串，便于后续脚本或条件引用 |
| `DETECT` | 旧定义中的根节点，读取已固定的项目候选 | 与 Git 来源对应的检测结果 |
| `PREPARE_SOURCE` | 仓库与提交 | `SOURCE_ARCHIVE` 类型的 `archive` |
| `PREPARE_NPM`、`PREPARE_UV` | 按固定提交和路径读取锁文件。后者还声明平台、Python 和来源模式 | 可交付构建步骤的依赖归档 |
| `RELEASE_ARCHIVE`、`FETCH_ARCHIVE` | 前者指定发行记录和附件名，后者指定 URL 与摘要 | `ARCHIVE` 类型的 `archive` |
| `DISCOVER_SPK` | 按网址与后缀定位 SPK | `url`，后续仍需下载和核对 |
| `USE_SPK`、`FETCH_SPK`、`CATALOG_SPK` | 分别引用已有包、按链接及摘要取得包、按套件源与设备条件选包 | `artifactId`、`packageId`、`version`、`sha256` |
| `DOWNLOAD_SPK`、`IMPORT_SPK` | 旧路径先从已检测发行附件按后缀下载，校验后再导入 | 下载只生成暂存文件，导入成功才返回草稿 ID |

#### 构建与交付

| 类型 | 输入与动作 | 输出及后续用途 |
| --- | --- | --- |
| `BUILD_APPLICATION` | 已审批配方、固定源码、目标架构及按需绑定的依赖 | 应用归档 `archive`，可供一个或多个组包步骤使用 |
| `PACKAGE_SPK` | 消费 `application` 归档和组包修订，按配置确定版本与元数据 | SPK 草稿 `artifactId` |
| `BUILD_SPK` | 原有合并构建路径，同一任务完成构建和组包 | SPK 草稿 `artifactId` |
| `SCRIPT` | 固定镜像、工作目录、脚本及显式声明的值或文件 | 按 `values.outputs` 返回结构化值，按 `files.output` 返回单个文件。通过 Worker 任务执行 |
| `CHECK_PACKAGE` | 将安装包实际标识与 `value` 比较 | 通过后沿用已有制品引用，只确认标识 |
| `VERIFY_SPK` | 检查安装包、目标 DSM、架构和可选校验要求 | 校验结果及已有制品引用，暂存文件可先验证再入库 |
| `DEVICE_ACCEPTANCE` | 对已验证的同一草稿申请并跟踪设备验收。矩阵需明确目标架构 | 验收状态、制品关联和可追溯的设备证据 |
| `APPROVAL` | 工作流决定模式或对指定制品的审批 | `approved`、`note`。通过制品审批时可传递对应 `artifactId` |
| `PUBLISH` | 核对批准的同一制品、策略、证据及取消状态 | 成功后可查询制品与发布事件。设备可见性还取决于目录筛选 |

#### 控制流与外部服务

| 类型 | 输入与动作 | 输出及限制 |
| --- | --- | --- |
| `IF`、`MERGE` | 前者对绑定值求条件，后者汇合至少两条入线 | 条件决定 `TRUE` 或 `FALSE` 分支。汇合仅同步执行进度 |
| `GATE` | 等待人工给出工作流决定 | `approved`、`note`，不授予发布资格 |
| `CALL` | 按固定修订、入参和输出绑定启动子运行 | 子流程结果 `result`。父节点按子运行 ID 跟踪 |
| `FOR_EACH` | 遍历 JSON 数组，最多 256 项，并发上限 16 | 汇总 `results`，循环验证模式还提供 `artifactIds` |
| `REPEAT` | 按次数重复执行，最多 256 次，可按配置在结果为真时停止 | 汇总 `results`。嵌套调用会估算子运行总数，超过 512 时拒绝定义 |
| `HTTP`、`NOTIFY` | 通过已配置的连接发起请求，通知也可走收件人配置 | 动作型调用提供 `status` 与 `body`。独立通知投递另有记录，需确认对端处理结果 |

具体分派见 [WorkflowExecution.executeStep](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java)。继续追踪资源获取看 [WorkflowResources](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowResources.java)，执行任务看 [WorkflowBuilds](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowBuilds.java)，子运行看 [WorkflowChildren](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowChildren.java)，外部请求看 [WorkflowMessages](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowMessages.java)。

## 节点状态与持久化

[Slot](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/Slot.java) 按节点 ID 保存。`RUNNING` 表示一次运行被编排器领取，节点自身有另一组状态。Worker 任务也有独立状态和租约。把三者分开看，才知道等待发生在哪一层。

| 节点状态 | 进入原因 | 下次推进依据 |
| --- | --- | --- |
| `PENDING` | 已初始化或重新排队 | 检查前置条件和 `readyAt`。从此状态实际开始一次执行时，`attempts` 增加 |
| `WAITING` | 构建尚未结束、子运行未完成、等待设备或人工决定 | 已有任务按 `buildId` 查询，子流程按 `children` 查找，审批可由人工决定唤醒。轮询本身不增加执行次数 |
| `SUCCEEDED` | 节点完成，包括成功记录一次拒绝决定 | 继续检查 `decision`、输出和边条件，拒绝决定不会沿审批的默认成功边发布 |
| `FAILED` | 执行失败或未达到验收条件 | 可触发匹配的失败分支。重试需经过控制服务 |
| `SKIPPED` | 入口未选择、分支不匹配或后续不再可执行 | 不产生所需值或文件。重试上游时由控制服务判断能否恢复 |
| `STALE` | 完整性检查失败且原暂存附件已不在磁盘 | 保留来源需要重新下载的事实。重试时检查来源和暂存文件 |

[写回逻辑](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowStateStore.java)把节点 JSON、运行状态与下次可领取时间放在同一事务中更新。运行行的 `build_id`、`artifact_id` 只保留首先找到的非空引用。`next_step` 用于进度和兼容旧数据，有多分支时不能用它代替 `nodes_json`。同一节点的 `incoming` 记录实际采用的入线，`outputs` 是执行结果，脚本输出还可以按 `buildId` 从任务值记录读取，`log` 只保留最近的事件。完整的构建尝试日志另按任务查询。

## 并发、幂等与恢复

1. **防止重复入队。** 无显式执行 ID 时，平台以项目、流程修订、规范化候选和可选入口 ID 生成稳定运行 ID。指定入口的事件按项目、入口和事件标识生成 ID。定时检查还会按跟踪策略查找已有版本。数据库对同一运行 ID 的重复插入忽略。不同版本可以有不同运行 ID，系统不保证同项目所有版本按发布时间串行完成。参见[触发入口](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowLaunch.java)与[运行 SQL](../../server/src/main/resources/mapper/upstream/UpstreamWorkflowRunMapper.xml)。
2. **领取和写回。** [编排执行器](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java)先处理待取消运行，再按可用时间、创建时间和 ID 取一条到期运行。条件更新成功后将状态置为 `RUNNING`，可用时间推后 20 分钟。写回时比较原状态和预期时间，阻止失效执行者覆盖新结果。这个时间只约束编排领取，Worker 任务有独立租约。
3. **异步等待。** [构建节点](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowBuilds.java)保存任务 ID 后，后续轮次查询该任务。独立分支可以先后提交多个构建并在 Worker 上并发执行。实际并发受可用实例、架构、全局与宿主额度及资源保护限制。[子流程](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowChildren.java)还受自身并发参数限制，`FOR_EACH` 只接受不超过 256 项的数组。
4. **重新计算状态。** 有立即可推进的节点时回到 `QUEUED`，只有未来到期的候选节点时进入 `WAITING`。没有可推进节点时，只要仍有失败节点就记为 `FAILED`，否则为 `SUCCEEDED`。失败分支可以执行通知，但通知成功不会抹去原失败。监控流程也可以成功结束，是否已发布须另查发布节点和制品状态。
5. **外部副作用。** 数据库提交与外部 HTTP 调用无法合成一次原子操作。若对方已成功处理请求而本地未写回，恢复时可能重复发送。[HTTP 节点](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowHttp.java)发送由运行和节点标识生成的 `Idempotency-Key`。接收端应保存处理结果并对重复键返回相同结果。

## 哪些失败可以重试

| 情形 | 处理及限制 |
| --- | --- |
| 发行归档、资源或环境节点发生已分类的传输中断 | 按传输次数和间隔再次尝试。摘要不匹配与业务失败不会套用这一规则 |
| 构建主配方失败 | 仅在配置了不同的备用修订，且主配方在自定义构建步骤、镜像检查或应用构建阶段失败时允许切换。拉取源码失败不触发切换 |
| 手工重试失败节点 | 必须无取消请求、运行未被领取执行，且该节点的后继没有实际尝试过。重新排队时可恢复被跳过的后继，必要时补回缺失的暂存下载。设备验收节点禁止直接重放 |
| 取消运行 | 先登记取消请求，停止继续推进。共享构建仍有其他活跃消费者时保留，独占构建等待 Worker 确认。存储层以失败状态收尾，并通过取消记录区分业务失败 |

[运行控制](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowControls.java)处理人工重试和取消。[定时补试判定](../../server/src/main/java/com/morningtider/spk/upstream/component/WorkflowRecovery.java)另外限制失败类型、重试预算及会产生副作用的节点。排障时分别核对调度检查、运行和构建尝试。

### 诊断和继续执行

工作台的失败原因来自 [BuildFailureDiagnosis](../../server/src/main/java/com/morningtider/spk/build/component/BuildFailureDiagnosis.java)。先看 Worker 上报阶段，再按本次失败日志预览匹配受控提示。历史节点只有在构建、租约和完成时间对应时才补充诊断。列表不批量读取旧日志，详情缺少证据时保留阶段提示。项目测试独立显示，未配置测试不能解释构建为什么失败。日志只辅助定位。

[补试条件](scheduling-design.md#4-区分补查与补试)满足后，原运行保留已成功节点和固定输入。组包复用已绑定的应用归档，Worker 继续校验内容。缺失或校验失败的输入不能当作成功。构建步骤内部可以复用已验证的依赖和成功提交的层缓存，不从执行到一半的 shell 指令继续。审批、发布和设备操作仍按原授权执行。

历史修复走[隔离试构建](../projects/recipe-replay.md)。`RepairReuseMatcher` 仅在当前项目、授权、固定输入、镜像、架构与失败阶段输出匹配时显示已验证且已审批的差异。`reuse` 在事务内复核，写入来源关系并创建新任务，结果须重新校验并审批。旧记录缺少匹配依据时返回空候选。回归入口为 `RestrictedRecipeReplayTest`。

## 验收与发布边界

- 受管组包先校验脚本输入，再在[写入外层归档](../../worker/package-spk.py)时将 `scripts/` 及其直属脚本统一为 `0755`。不更改工作区、`package.tgz` 或私有配置。Worker 在[制品回传前](../../worker/sspks/packaging/sspks_package.py)复核目录、脚本类型、权限和已批准脚本的内容，覆盖自动补齐的钩子。权限异常在 `validate-spk` 阶段失败。不能用演练解包后的权限代替原文件检查。直接接收的完整 SPK 不适用受管组包规则。回归见[权限测试](../../worker/tests/test_package_permissions.py)。
- `VERIFY_SPK` 检查文件、可选包标识与摘要、DSM 兼容性和部署限制，再调用自动验证。此节点接受 `PASSED` 和 `UNCOVERED`。后者说明缺少对应的验证覆盖，不能据此声称实际业务或设备验收已通过。
- [审批逻辑](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowReviews.java)区分普通流程决定和安装包审批。发布必须有同一草稿的肯定审批，明确拒绝会阻止该草稿发布。自动审批仍检查文件、来源策略、矩阵和适用的验收证据。
- [发布事务](../../server/src/main/java/com/morningtider/spk/upstream/component/WorkflowPublication.java)在准备依赖、核对文件后，再次确认取消状态、自动验证、矩阵和要求的实机证据。审批后证据过期仍会阻止发布。同批制品任一项发布失败，数据库事务回滚。事务不能撤销之前已发送的外部请求。
- [稳定版证据](../platform/source-policy.md)由 `SpkReleaseEvidence` 在制品上架时按包复核。流程发布同事务写入 `upstream_publication_receipts`。节点重入先匹配原运行、节点、整批在架制品和文件摘要，确认后只补记执行结果，变更后转人工复核。历史数据不补造回执。回归入口为 `SpkSourcePolicyTest` 和 `DsmPublishingFlowTest`。
- [灰度保护](../platform/release-channels.md)仅采纳加入批次后新鲜且可归属于当前制品的反馈。没有有效反馈的成员单独计数。阈值随可观察成员总数收窄，既有配置保持原值。回归入口为 `ReleaseChannelTest`。
- [官方目录核验](../../server/src/main/java/com/morningtider/spk/source/component/SynologyDownloadCenter.java)按目标和出口隔离缓存。事务外按需取得版本目录，再逐项核对文件。只有 [SynologyProbe](../../server/src/main/java/com/morningtider/spk/source/component/SynologyProbe.java) 的 GET 和 HEAD 可在共享时限内重试。事务中仅使用仍然有效的证据，切换出口后须重新核验。回归入口为 [SynologyDownloadCenterTest](../../server/src/test/java/com/morningtider/spk/source/component/SynologyDownloadCenterTest.java)，覆盖断流、限流、证书、出口变更与失败不放行。

## 开发一个可复用的脚本节点

假设多个项目需要把输入标签 `v2.4.1` 变成 `2.4.1`，并把是否带前缀交给后续条件判断。现有 `SCRIPT` 已能完成这项工作。用[节点库](../../web/src/components/WorkflowNodeLibrary.vue)保存脚本和契约，就能跨项目复制，平台代码无需识别具体仓库。

1. 在测试工作区添加脚本节点，ID 设为 `normalize`，工作目录设为 `.`，运行方式选 `python`。选择已核验、包含 Python 3 的固定摘要镜像。
2. 在[脚本字段](../../web/src/components/WorkflowScriptFields.vue)中声明输入 `tag` 为 `STRING`，首次测试填写常量 `v2.4.1`。声明输出 `version` 为 `STRING`、`prefixed` 为 `BOOLEAN`，无需文件端口。
3. 填入以下脚本。输入文件是 JSON 对象，输出键和类型必须与声明一致。执行端挂载约定见 [sspks_inputs.sh](../../worker/sspks/build/sspks_inputs.sh)。

```python
import json
import os
from pathlib import Path

inputs = json.loads(Path(os.environ["SPK_INPUTS"]).read_text(encoding="utf-8"))
tag = inputs["tag"].strip()
prefixed = tag.startswith("v")
version = tag[1:] if prefixed else tag
if not version:
    raise ValueError("标签缺少版本内容")
outputs = {"version": version, "prefixed": prefixed}
Path(os.environ["SPK_OUTPUTS"]).write_text(json.dumps(outputs), encoding="utf-8")
```

4. 将下游步骤的字符串输入绑定到 `normalize.version`。下例仅展示该输入项，在后继节点 `values.inputs` 中使用，同时把 `normalize` 加入其 `after`。

```json
{
    "name": "version",
    "type": "STRING",
    "binding": { "stepId": "normalize", "output": "version" }
}
```

5. 如需分支，在相应连线上判断 `normalize.prefixed EQ true`。比较值选布尔类型。用以下输入完成回归，再把脚本和端口保存到节点库。模板保存和项目定义保存分开进行，旧运行仍按自身快照执行。

| 输入 | 应观察到的结果 |
| --- | --- |
| `v2.4.1` | `version` 为 `2.4.1`，`prefixed` 为真 |
| `2.4.1` | `version` 为 `2.4.1`，`prefixed` 为假，真分支不执行 |
| `v` | 脚本失败，依赖成功输出的节点不能使用空版本 |
| 把下游绑定写成不存在的 `normalize.missing` | 保存前或服务端校验时应报告端口不匹配 |

脚本的普通输出用于日志。`SPK_OUTPUTS` 传递结构化结果，`SPK_OUTPUT` 仅用于已声明的单文件输出。镜像、命令、输入、输出、通知和日志都不能携带明文凭证。若需要平台授权连接、可信归档引用或制品状态变更，优先使用具备相应权限检查的内置节点。

## 新增内置节点时的改动顺序

先把需求写成输入、产物、权限、失败与重试条件。若它需要新的平台级能力，再沿以下顺序扩展。以已有的 `READ_SOURCE_VALUE` 为例，从端口顺着图编译器和执行器可追到读取固定源码字段的实现。

| 顺序 | 代码入口 | 完成判据 |
| --- | --- | --- |
| 1. 领域模型 | [Kind 与 Step](../../server/src/main/java/com/morningtider/spk/upstream/dto/UpstreamWorkflowDto.java)、[共享端口](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowPorts.java) | 确定是否支持独立工作区、内联循环、条件分支和制品归属。固定端口与动态端口分别测试 |
| 2. 保存和预览 | [WorkflowDefinitions](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)、[图编译器](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java) | 校验配置、权限、输入来源和拓扑。预览与保存使用相容的规则，拒绝跨项目越权、缺失端口和类型错误 |
| 3. 运行与恢复 | [分派](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java)、[状态](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/Slot.java)、[取消及重试](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowControls.java) | 长任务持久化引用，后续按引用查询。覆盖超时、失效写回、取消和重放，明确外部操作的幂等依据 |
| 4. 执行权限 | [任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java)、[Worker 协议](worker-design.md) | 只有涉及执行协议时才增加 Worker 能力要求。旧 Worker 不会领取无法执行的格式，旧修订仍可恢复 |
| 5. 工作台与移植 | [画布](../../web/src/pages/AdminWorkflowPage.vue)、[API 类型](../../web/src/api/upstreamWorkflow.ts)、[移植规则](../projects/workflow-library.md) | 新建、编辑、复制、保存、重开和历史运行展示一致。导出前识别部署相关参数，在目标环境重新绑定 |
| 6. 回归与说明 | [节点操作](../projects/configuration.md)、下方测试入口 | 用两个不同来源或项目参数复现同一能力，验证正常、错误、重试和兼容路径，检查日志不暴露敏感信息 |

## 修改后如何验证

在仓库根目录运行 `bash tools/check.sh server`。接入页面的回归可在 `web/` 目录执行 `node --test tests/monitorBatch.test.mjs tests/upstreamMonitors.test.mjs`。重点核对以下场景。

- [批量登记测试](../../web/tests/monitorBatch.test.mjs)覆盖清单校验、仓库去重、提交错配和失败重试。[接入设置测试](../../web/tests/upstreamMonitors.test.mjs)核对源码和成品两条路径的人工审批默认值、修订与首次入队请求。
- [发布与编排集成测试](../../server/src/test/java/com/morningtider/spk/repository/DsmPublishingFlowTest.java)覆盖监控转换后等待人工审批、重复初始化、条件分支、审批拒绝、共享构建取消和检查期间修订变化。
- [自动工具链流转测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/AutomaticToolchainFlowTest.java)覆盖版本兼容复用、变更派生、歧义、手动锁及 Worker 接收的实际步骤。[构建节点测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowBuildsTest.java)用于核对构建提交和输出。
- [恢复规则测试](../../server/src/test/java/com/morningtider/spk/upstream/component/WorkflowRecoveryTest.java)覆盖补试间隔、次数与禁止重放的副作用。
- [自动验证测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowVerificationTest.java)和[设备验收测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowAcceptanceTest.java)覆盖证据失效、不同草稿隔离、多架构部分失败和取消。设备测试使用隔离替身，真实 DSM 行为仍需现场验收。

### 在空库验证持续更新和人工审批

使用 JDK 21 和[开发环境中的 Python 3.12](architecture.md#构建和测试)，从仓库根目录运行以下命令。验收工具需要支持安全解包的 Python 归档接口。

```sh
cd server
mvn -Dplatform.local-build.python="$(command -v python3.12)" \
    -Dtest=DsmPublishingFlowTest#scheduledSourceUpdateRequiresVerificationAndManualApproval test
```

用例在临时 SQLite 中创建三个合成项目。每个项目先按日历记录 `v1.0.0`，再用 `MANUAL` 和 `startNow: false` 启用源码构建。测试推进到下一次检查时间，让上游返回 `v1.1.0` 和新提交，检查两阶段任务使用同一版本 `1.1.0-1`，组包引用本次应用归档的摘要。

| 验收要求 | 预期结果 |
| --- | --- |
| 两个工作目录不同的项目只强制检查归档 | 归档检查通过，未提供启动入口的进程检查标记为 `UNCOVERED`。草稿等待人工决定，审批后才执行发布。套件源出现新版本，下载字节与回传的 SPK 一致 |
| 第三个项目强制检查进程 | 缺少启动入口使验收失败，审批和发布节点未执行。强行提交审批返回 HTTP 409，套件源不展示该草稿，下载接口返回 HTTP 404 |

等待审批、发布完成或验收失败后再次检查相同标签，调度记录均指向原运行。每个项目只产生一项应用构建和一项组包任务，成功时仅有一条发布记录。测试模拟上游 HTTP 响应和 Worker 构建产物，调用真实的[验收工具](../../worker/sspks_acceptance.py)做静态检查，通过 MockMvc 验证领取、回传、审批及套件源响应。整个过程无需生产项目、Docker 或 NAS，未覆盖应用启动和实机升级。

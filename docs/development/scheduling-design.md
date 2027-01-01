# 调度设计与并发边界

[开发手册](README.md) · [设置检测时间与版本策略](../projects/configuration.md) · [实例池与资源保护](../operations/resources.md)

调度分为版本检查、流水线推进、实例准备和任务领取。一次检查显示 `STARTED` 只说明已入队或已补试，最终结果要看关联运行。排查时从工作台记录出发，沿下表找出停在哪一步。

| 问题 | 核对记录 | 下一步 |
| --- | --- | --- |
| 到点是否检查了上游 | `upstream_workflow_schedule_checks` 的项目、入口、计划时刻、检查时刻和结果 | [入口时钟](#1-从到点到执行)和[迟到检查处理](#2-领取与入队的事务边界) |
| 为什么跳过、沿用或补试原运行 | 检查关联的运行 ID、`upstream_workflow_runs` 中的修订、固定输入和节点结果 | [版本判定](#3-选版本去重和并发)、[失败恢复](#4-区分补查与补试)和[流水线设计](workflow-design.md) |
| 为什么没有新进程 | 实例池策略、主机最近上报、成员 PID、排空标记与事件 | [实例数量决策](worker-design.md#平台怎样确定本轮数量) |
| 有空闲进程为何仍排队 | 节点对应的 `spk_build_tasks`、执行能力、尝试记录、有效租约和同机预留 | [构建领取与容量](#5-构建领取与容量) |

一次运行可产生多个节点任务，同一任务重试可有多条领取记录。核对日志时应同时记录运行 ID、节点、任务 ID 和尝试 ID，避免把同一上游版本的几次失败混在一起。

## 1. 从到点到执行

```mermaid
flowchart TD
    A[平台上游扫描] --> C[检查项目是否到期]
    B[独立日历或定时入口] --> D[领取时刻并固定检查配置]
    C --> D
    D --> E[查询上游候选版本]
    E -->|临时错误| F[记录失败并按策略安排补查]
    F -->|仍有效且到达补查时刻| F1[关联原记录并新建补查]
    F1 --> E
    E -->|返回结果| G{配置仍有效且有候选版本}
    G -->|否| S[记录跳过原因]
    G -->|是| H{入口与版本去重}
    H -->|首次命中| I[创建运行快照]
    H -->|已有有效运行| S
    H -->|同一运行失败| J{符合安全补试条件}
    J -->|否| S
    J -->|是| K[恢复原失败节点]
    I --> L[编排器推进可执行节点]
    K --> L
    L -->|需要构建| M[构建队列]
    M -->|等待兼容执行端| N[Worker 申请领取]
    N -->|能力与余量满足| O[写入租约和资源预留]
    N -->|暂不满足| M
```

此图覆盖有 Git 来源的定时流水线。工作空间任务没有上游标签，直接构造工作空间输入。没有配置流水线的项目还可以走原有自动构建路径。

| 入口 | 时钟与相互关系 | 实现 |
| --- | --- | --- |
| 跟随平台检测 | 服务就绪后加载平台策略，策略提交后重新设置。未覆盖时读取部署的 Cron 和时区，表达式为 `-` 时停用。每轮顺序扫描项目，单个项目失败后继续。旧项目间隔限制最早检查时间，实际还需等下一轮平台扫描 | [PlatformSchedules](../../server/src/main/java/com/morningtider/spk/platform/component/PlatformSchedules.java)、[UpstreamCheckScheduler](../../server/src/main/java/com/morningtider/spk/upstream/scheduling/UpstreamCheckScheduler.java) |
| 默认入口独立日历 | 保存独立日历后，平台扫描会跳过该项目的默认入口。项目日历只领取启用调度的流程 | [项目间隔判断](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/UpstreamScheduleServiceImpl.java)、[日历领取 SQL](../../server/src/main/resources/mapper/upstream/UpstreamWorkflowScheduleMapper.xml) |
| 额外定时入口 | 各入口分别维护规则和下次触发时刻。停用平台上游扫描不会关闭独立入口。工作空间旧式固定间隔另有轮询 | [入口领取 SQL](../../server/src/main/resources/mapper/upstream/UpstreamWorkflowEntryMapper.xml)、[UpstreamWorkflowRunner](../../server/src/main/java/com/morningtider/spk/upstream/scheduling/UpstreamWorkflowRunner.java) |

编排器启用时，启动约 5 秒后开始轮询。推进运行和投递通知各自完成一轮后等待 3 秒，工作空间间隔和日历扫描各自等待 5 秒。日历扫描依次处理最多 32 条额外入口、32 条默认日历、16 条到期补查。单轮耗时、队列长度和网络都会造成延迟。这些间隔不能当作执行时限，也不代表四个构建名额。

[日历推进算法](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowCalendar.java)对固定间隔保留原计划相位，对 Cron 按配置时区找当前时间之后的下一次触发。例如每小时第 10 分执行，原计划 09:10，停机到 11:35 恢复。日历领取一次到期记录，下一次排在 12:10，不逐条补跑 10:10 和 11:10。

## 2. 领取与入队的事务边界

[WorkflowScheduling](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowScheduling.java) 将远端版本查询放在两次数据库事务之间。这样查询上游期间可以继续编辑配置，也需要防止旧结果覆盖新配置。

1. **领取。** 独立日历用原触发时间和规则内容作为条件推进下一次触发时间。只有更新成功的调用方才能开始检查。在同一事务写入 `CHECKING` 并固定检查输入。检查 ID 由项目、入口和计划时刻生成。平台扫描的旧式间隔领取在检查事务之前单独完成，未配置间隔时直接跟随扫描。
2. **查询。** 固定输入包括项目、流程修订、时间规则、入口规则和标签策略。访问上游时检查自己是否仍有效。按变化触发的检查遇到同一入口更新的计划时刻，会放弃迟到结果。
3. **落库。** 再次核对检查状态、触发入口、配置修订和候选提交。停用、移除、修订变化或没有可构建版本时写 `SKIPPED`。创建运行或恢复节点与写回 `STARTED` 在同一事务发生。检查记录只能从 `CHECKING` 完成一次。
4. **中断恢复。** 检查超过 10 分钟没有结果时，历史查询显示检查中断，允许人工补查。补查创建独立检查记录并关联原检查，保留原计划时刻。旧查询不能在被接替后再次入队。详见[检查与补查 SQL](../../server/src/main/resources/mapper/upstream/UpstreamWorkflowScheduleCheckMapper.xml)。

## 3. 选版本、去重和并发

一次轮询只选一个候选版本。按 [GitHub 版本解析器](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GithubUpstreamVersionService.java) 的实现，默认正式 Release 查询上游 latest。设置前缀或允许预发布后，按规则比较候选版本。最高稳定标签按数字版本排序。指定标签和分支解析到具体提交。回退模式仅当前一来源没有结果时依次尝试正式发行、指定标签、指定分支。

[WorkflowQueueing](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowQueueing.java) 先尝试复用历史记录，再决定是否需要适配工具链和创建新运行。查询上游元数据与 Worker 拉取完整源码是两个阶段，项目分析、手动重跑、恢复失败等路径也可能读取源码。

| 策略 | 版本与批次判定 |
| --- | --- |
| 仅新标签 | 同项目、入口、仓库和标签已有未取消的主运行处于排队、执行、等待或成功时跳过。同名标签变更时，带构建和验收的入口按重发批次查重 |
| 按分支变化 | 同一范围内比较来源、引用和提交。同一提交已有上述记录时，单独修改流程修订不会自动重建 |
| 标签允许重发 | 比较项目、流程修订、固定候选及入口。候选含来源、引用、提交和按名称与下载地址排序的附件。修改修订可能产生新的运行 |
| 每次到点执行 | 额外入口未启用仅版本变化时，按项目、入口和计划时刻标识批次。工作空间同样按批次执行 |

定时检查先保存[版本对照](continuous-delivery.md#发行版与标签的版本对照)，以提交及按名称、大小、摘要排序的附件清单识别内容。无摘要时用附件修订和去掉临时参数的下载地址。相同内容的重发恢复保留原批次，内容从甲变为乙再变回甲会产生两个不同批次。入口按可达步骤判断是否可以自动重建。由标签生成版本的组包节点对每次重发独立预约修订号，补试和矩阵子运行沿根运行复用。发布事务在写回执前重新核对批次、运行证据和审批，已有成功回执只核对原制品。可用 `cd server && mvn -Dtest=ReleaseTrackingTest,ReleaseQueueTest,WorkflowReissueVersionTest,ReleasePublicationTest,ReleaseDeliveryHealthApiTest,VerificationToolTest test` 回归。

未命中前置去重时，按变化调度还会匹配确定性运行 ID、相同固定输入的手动运行和工具链迁移前的修订。失败记录不会因「仅新标签」被直接视作已成功，但仍须通过下一节的补试判断。

**同一项目允许多个运行重叠。** 例如 09:00 检测到 v1.1，09:30 仍在构建，此时检测到 v1.2。后者可独立入队。两次构建若都满足领取条件且有两个空闲实例与并发额度，就有机会并行。若只有一个可用名额，后者排队。若 v1.2 和 v1.3 都在两次扫描之间发布，最高稳定标签策略可能只看到 v1.3。不能由定时轮询推导出每个版本都会构建，也不能从入队顺序推导出发布顺序。

**构建任务还有单独的版本冲突检查。** 上游标签和 SPK 的最终版本是两份输入。两个标签若映射到同一 SPK 版本，且目标架构重叠，[构建入队检查](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) 会先尝试复用相同任务 ID。若同项目的另一个出包任务已排队，或在执行、取消中且租约有效，冲突任务将被拒绝并报 `BUILD_PACKAGE_VERSION_BUSY`。仅生成应用载荷的任务不占用这个出包版本。

[运行队列](../../server/src/main/resources/mapper/upstream/UpstreamWorkflowRunMapper.xml)按可执行时间、创建时间和 ID 选择一条到期记录，没有按项目加互斥锁。[WorkflowExecution](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java) 优先处理取消，领取普通运行时将可再次领取时间推后 20 分钟，再选取当前可执行节点。这个时间保护编排推进。构建执行另有独立租约。

## 4. 区分补查与补试

| 发生位置 | 触发条件 | 后续动作 |
| --- | --- | --- |
| 获取版本时失败 | 上游返回可识别的临时异常，仍有补查预算 | 记录失败并预约补查。首次间隔至少 60 秒，随后翻倍，尊重上游给出的更晚恢复时间。新一轮同入口检查会清除更早的待补查记录 |
| 提交运行时失败 | 版本查询已完成，入队阶段异常 | 记录提交失败，不套用查询退避。核对检查历史和配置后决定是否人工补查 |
| 已入队的构建失败 | 后续按变化检查再次命中同一失败运行，并符合下列限制 | 复用原快照，从原失败节点补试。未达到最小间隔时等待下一次有效检查，不单独在间隔到期时唤醒 |
| 节点或传输内部重试 | 节点策略或 Worker 获取策略允许 | 在自身范围内处理，不计入定时恢复次数 |

[WorkflowRecovery](../../server/src/main/java/com/morningtider/spk/upstream/component/WorkflowRecovery.java) 允许确认未领取的排队超时，或状态为 `FAILED` 且执行项目命令前发生的三种临时错误。源码传输中断为 `source-transient`，连接 Docker 或拉取镜像的临时错误为 `docker-transient`，依赖下载中断为 `dependency-transient`。服务端验证租约、从 `claimed` 开始的阶段顺序、终止阶段和失败标识。旧 Worker 仅报源码中断却没有阶段轨迹时，按普通取源失败处理。脚本打印的超时、退出码、诊断文字和测试状态都不能授予自动补试资格。

GitHub 只读请求按[网络出口设置](../operations/network.md#github-api-查询超时与备用出口)解析主出口、备用代理和读取时限。连接或响应体传输中断、超时、408、500、502、503、504 可以依次尝试已授权出口。每个出口最多使用一次。只有手动检查且无备用时才允许原地重发一次。定时检查用完出口后保留临时异常类型，交给持久化补查队列。限流和带 `Retry-After` 的响应沿用身份退避，认证、证书、错误响应格式和主动中断不会触发换线。

请求接受 gzip 和未压缩响应。传输和解压都限制大小，校验完成后才写入 ETag 缓存。按身份、出口和包含页码的 URI 分开缓存，仅在服务端确认匹配的 304 后复用。发出的条件必须对应当前缓存。响应中的 ETag 按弱比较核对，允许同一标识增减 W/ 前缀，标识值不同则拒绝复用。发行列表仍比较各页符合前缀和预发布规则的版本。根据分页关系判断是否还有下一页，未提供分页信息时按条数继续，不跟随第三方地址。参见 [GitHub 请求回归](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/GithubRouteTest.java) 和 [版本选择回归](../../server/src/test/java/com/morningtider/spk/upstream/GithubUpstreamVersionServiceTest.java)。

还要同时检查原运行未请求取消、修订相同、触发方式为手动或定时、无父运行和额外参数，入口及根节点、仓库、凭证标识和固定候选均相同。版本回退、分支改写或已有更新运行时不恢复旧批次。必须只有一个失败节点，属于构建、脚本或组包类，具备构建记录且其下游尚未尝试。首次定时运行、手动首跑和节点内部重试不占调度补试次数。关闭补试、预算耗尽或距离上次失败不足策略间隔时，在检查历史写明原因。

## 5. 构建领取与容量

### 先预测需求，再决定谁领取

[WorkerPoolDemand.forecast](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolDemand.java) 用管理器上报的架构、协议与资源估算新增进程能否领取任务。预测会跳过超出排队期限的构建，检查镜像预热和构建额度，并排除近 45 秒已经触发其他实例启动的任务键。这个短期标记保存在成员的 `intent` 中，领取后清除。它减少跨池重复启动，不会将任务锁定给某个进程。

真正的领取由 Worker 主动发起。下面展示两个实例同时申请最后一个可用构建名额时的顺序。假设都已完成预检、没有可领取的镜像预热，且实例甲先获得队列写权限。

```mermaid
sequenceDiagram
    participant A as 实例甲
    participant B as 实例乙
    participant S as 平台领取接口
    participant Q as SQLite 队列与预留表
    par 两个独立的领取请求
        A->>S: 账号甲、目标架构、协议和执行额度
    and
        B->>S: 账号乙、目标架构、协议和执行额度
    end
    S->>Q: 甲取得写权限，清理过期状态，读取策略与有效租约
    Q-->>S: 尚有一个名额，返回匹配的排队任务
    S->>Q: 条件更新为运行中，写入租约、尝试、预留与执行策略
    Q-->>S: 提交成功
    S-->>A: 返回本次任务和租约
    S->>Q: 乙取得写权限，按当前时间重新统计占用
    Q-->>S: 已达全局并发上限
    S-->>B: 本轮无任务
    A->>S: 在有效期内续租并提交结果
    S->>Q: 仅接受当前身份和有效租约对应的结果
```

数据库写权限只覆盖一次领取事务，执行构建期间不会一直持有该锁。若甲的事务回滚，乙会按实际已提交的数据重新判断。若还有名额和其他可执行任务，乙可以领取另一项任务并与甲并行。

### 领取条件和冲突处理

| 顺序 | 核验项 | 不满足时的行为 |
| --- | --- | --- |
| 1. 执行能力 | [BuildWorkerController](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java) 和 [BuildCapacity](../../server/src/main/java/com/morningtider/spk/build/dto/BuildCapacity.java) 检查目标平台、执行协议、构建时限及客户端和构建器内存上限 | 旧协议不能领取覆盖了执行额度的任务。额度不匹配时返回空并记录原因 |
| 2. 身份与占用 | [BuildAdmission](../../server/src/main/java/com/morningtider/spk/build/component/BuildAdmission.java) 核对受管实例预检为 `READY`、宿主归属一致、已登记凭证、管理器最近 45 秒有上报且仍允许领取。每个账号一次只持有一份有效租约，全局并发上限始终生效 | 排空、同账号已有任务或全局满额时暂缓领取 |
| 3. 候选顺序 | [候选 SQL](../../server/src/main/resources/mapper/build/BuildTaskMapper.xml) 按目标平台、步骤协议、脚本文件与值传输、Compose、升级钩子等筛选，按排队时间与任务 ID 排序 | 关闭资源调度只取首个兼容任务。开启后每页 32 条，选择第一个能容纳的任务，小任务可能先于大任务执行 |
| 4. 条件写入 | [BuildTaskServiceImpl.claim](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) 只领取仍为 `QUEUED` 的任务，写入执行策略修订、超时、尝试信息与资源预留 | 条件更新失败时不发租约。任务所需[网络出口](../../server/src/main/java/com/morningtider/spk/build/component/WorkerRoutePolicy.java)已撤销时抛出 `WORKER_ROUTE_REVOKED`，本次事务回滚 |

镜像预热和构建共享[资源预留账本](../../server/src/main/resources/mapper/build/BuildReservationMapper.xml)。有效的 `RUNNING` 构建、`CANCELLING` 构建和 `RUNNING` 预热都占名额。取消请求发出后，要等任务结束或租约过期才释放名额。[预热队列](../../server/src/main/resources/mapper/build/BuildImageMapper.xml)还限制全平台同时只运行一项预热，且要求执行端匹配目标架构及离线归档能力。

### 资源预算怎样计算

实际领取时，开启资源调度才额外检查单机并发、资源压力和下表预算。受管池创建常驻进程也要有可用的宿主与 Docker 采样，空闲进程的新增任务预算记为零。资源调度关闭时，空池仍可按需唤醒首个成员，自动模式不再依据积压继续增加成员。手动指定常驻或固定数量的行为见[实例池设计](worker-design.md#保存策略时)。

| 任务类型 | 内存与 CPU 估算 | 工作区磁盘预留 |
| --- | --- | --- |
| 镜像预热 | 512 MiB、500 毫核 | 1 GiB |
| 普通构建 | 无步骤配置时 1 GiB、1000 毫核。顺序执行的多个步骤分别取内存和 CPU 的最大值，100% CPU 折算为 1000 毫核 | 512 MiB |
| 含 BuildKit 的构建 | 客户端按步骤内存估算，未指定时取客户端上限的三分之一且至少 1 GiB。再加构建器内存上限的一半且至少 1 GiB。CPU 加上构建器配额，缺省加 2000 毫核 | 2 GiB |

同项目、流水线修订、镜像和目标平台下，查询最近 8 次有实测峰值的领取记录。用其中的内存峰值加 20% 与步骤预算取较大值，CPU 峰值也与原预算取较大值。历史数据只会调高估算。预留控制能否接单，容器执行时仍受实际配置的硬上限约束。

1. **检查压力。** 若预检或采样缺失、仍有未上报宿主的旧租约、宿主或 Docker 的 CPU 使用率达到阈值、可用内存触及保留线，则暂缓新增工作。
2. **核对 CPU 和磁盘。** 同机已预留量加本次需求，CPU 不能超过宿主与 Docker 核数的较小值，磁盘不能超过工作区剩余空间减去最低保留量。
3. **扣除已经计入实测的部分。** 同机有效构建租约在最近 25 秒内上报的内存，按每项最多抵扣自身预留、合计最多抵扣 Docker 当前已用内存。将未抵扣的预留与新任务需求相加，分别和宿主、Docker 扣除保留线后的可用内存比较。macOS 本机没有其他有效任务时，宿主侧最多按 2 GiB 评估，Docker 侧仍检查全部预算。第二项任务起两侧均检查全部预算。

例如已有构建预留 3 GiB，其中 2 GiB 刚刚被有效采样确认，Docker 当前已用至少 2 GiB。新任务需要 2 GiB，扣除保留线后的两侧可用内存均须至少为 3 GiB。样本过期且没有后续读数时，所需余量回到 5 GiB。即便内存足够，单机或全局名额用完也要继续排队。

### 租约和过期处理

| 情况 | 平台规则 | 排查依据 |
| --- | --- | --- |
| 等了很久还未领取 | 超过排队时限的任务转为 `TIMED_OUT`，未领取的记录没有租约 | 只有领取前的排队超时才可能按[调度补试规则](#4-区分补查与补试)恢复 |
| 已领取的构建 | 支持心跳时先发 90 秒租约。续租更新至当前时间加 90 秒，最多到领取时间加构建时限再加 300 秒。未启用心跳的旧客户端直接使用硬截止时间 | [续租 SQL](../../server/src/main/resources/mapper/build/BuildTaskMapper.xml) 要求当前租约仍有效、任务仍在运行、尚未到达硬截止。迟到的旧心跳不能恢复任务 |
| 连接中断或取消 | [HTTP Worker](../../worker/sspks/runtime/sspks_transport.py) 收到明确的租约失效响应或发现约 70 秒未成功续租时请求停止本地工作 | 过期清理将运行中任务转为 `TIMED_OUT`，取消中任务转为 `CANCELLED`。已执行的命令可能产生副作用，不能自动重放 |
| 镜像预热 | [BuildImageServiceImpl](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildImageServiceImpl.java) 发放 6 分钟独立租约，按相同租约回传镜像 ID 或失败原因 | 超时显示为 `FAILED`，失败原因为 `TIMED_OUT`，不使用构建的续租窗口 |

## 6. 改动前后的验证

在仓库根目录执行 `bash tools/check.sh server`。修改检查事务、版本匹配或领取 SQL 时，优先核对以下用例。

| 风险 | 回归依据 |
| --- | --- |
| 版本排序、包含预发布、指定分支回退 | [GithubUpstreamVersionServiceTest](../../server/src/test/java/com/morningtider/spk/upstream/GithubUpstreamVersionServiceTest.java) |
| 错过时刻、旧查询迟到、重复检测 | [DsmPublishingFlowTest](../../server/src/test/java/com/morningtider/spk/repository/DsmPublishingFlowTest.java) 中的 `mixedScheduleEntriesSkipMissedTicksWithoutLosingTheirPhase`、`scheduledCheckMustNotRunAnEditedWorkflowWithAnOldResult` |
| 失败恢复预算、手动首跑、取消和旧修订 | [WorkflowRecoveryTest](../../server/src/test/java/com/morningtider/spk/upstream/component/WorkflowRecoveryTest.java)、[WorkflowToolchainMigrationTest](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowToolchainMigrationTest.java) |
| 同机竞争、过期读数、预热与构建共享额度 | [BuildAdmissionTest](../../server/src/test/java/com/morningtider/spk/build/BuildAdmissionTest.java) 中的 `concurrentWorkersShareHostAndGlobalCapacity`、`measuredUsageCountsOnlyOnceAndOnlyWhenFresh` 和 `imagePrewarmAndBuildCompeteForSameHost` |
| 多台主机争抢最后一个名额、架构不匹配、手动缩容保护在途任务 | [WorkerPoolDemandTest](../../server/src/test/java/com/morningtider/spk/build/WorkerPoolDemandTest.java) 和 [ManagedPoolHttpTest](../../server/src/test/java/com/morningtider/spk/build/ManagedPoolHttpTest.java) |

在隔离环境复现并发时，先让两个兼容的实例同时申请同一个任务，核对只有一条有效租约和一份本次预留。再提交两个不同版本的任务，分别把全局上限设为 1 和 2，保持单机额度与两侧内存充足，核对排队与并行的差别。最后在重试后提交上一轮的心跳和结果，确认新尝试不受影响。记录时间、尝试 ID、实例和调度原因，避免在记录中写入凭证。

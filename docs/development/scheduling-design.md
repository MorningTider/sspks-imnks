# 调度设计与并发边界

[开发手册](README.md) · [设置检测时间与版本策略](../projects/configuration.md) · [实例池与资源保护](../operations/resources.md)

维护调度时，先区分三个问题。入口到点后是否要检查版本？本次结果是否需要创建或恢复运行？已经入队的构建此刻能否领取？三者分别由调度检查记录、流水线运行记录和构建租约回答。一次检查显示 `STARTED` 只说明已入队或已补试，最终结果要看关联运行。

## 1. 从到点到执行

```mermaid
flowchart TD
    A[平台上游扫描] --> C[检查项目是否到期]
    B[独立日历或定时入口] --> D[领取时刻并固定检查配置]
    C --> D
    D --> E[查询上游候选版本]
    E -->|临时错误| F[记录失败并按策略安排补查]
    F --> D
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
    M --> N[Worker 申请领取]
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
| 仅新标签 | 同项目、入口、仓库和标签已有未取消的主运行处于排队、执行、等待或成功时跳过。标签指向新提交、附件重发仍可能跳过 |
| 按分支变化 | 同一范围内比较来源、引用和提交。同一提交已有上述记录时，单独修改流程修订不会自动重建 |
| 标签允许重发 | 比较项目、流程修订、固定候选及入口。候选含来源、引用、提交和按名称与下载地址排序的附件。修改修订可能产生新的运行 |
| 每次到点执行 | 额外入口未启用仅版本变化时，按项目、入口和计划时刻标识批次。工作空间同样按批次执行 |

未命中前置去重时，按变化调度还会匹配确定性运行 ID、相同固定输入的手动运行和工具链迁移前的修订。失败记录不会因“仅新标签”被直接视作已成功，但仍须通过下一节的补试判断。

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

[WorkflowRecovery](../../server/src/main/java/com/morningtider/spk/upstream/component/WorkflowRecovery.java) 只允许可确认的源码传输中断（`FAILED` 且阶段为 `source-transient`）或领取前排队超时。普通 `fetch-source` 错误、已开始执行的构建命令失败、审批及发布失败都不满足此规则。

还要同时检查原运行未请求取消、修订相同、触发方式为手动或定时、无父运行和额外参数，入口及根节点、仓库、凭证标识和固定候选均相同。版本回退、分支改写或已有更新运行时不恢复旧批次。必须只有一个失败节点，属于构建、脚本或组包类，具备构建记录且其下游尚未尝试。首次定时运行、手动首跑和节点内部重试不占调度补试次数。关闭补试、预算耗尽或距离上次失败不足策略间隔时，在检查历史写明原因。

## 5. 构建领取与容量

[BuildTaskServiceImpl.claim](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) 在写事务内锁定队列、处理过期任务、获取当前策略，再挑选候选任务。实例池决定准备多少进程，实际并发由每次领取时的决策控制。

- [候选 SQL](../../server/src/main/resources/mapper/build/BuildTaskMapper.xml)先按目标平台、步骤协议、脚本传输能力、Compose、升级钩子等条件筛选，按排队时间和任务 ID 排序。
- [BuildAdmission](../../server/src/main/java/com/morningtider/spk/build/component/BuildAdmission.java)核对受管实例与宿主归属、预检状态及最近心跳。单个 Worker 只能持有一份有效租约。构建和预热共享[资源预留账本](../../server/src/main/resources/mapper/build/BuildReservationMapper.xml)，全局上限始终生效。
- 开启资源调度时另查单机上限、宿主和 Docker 的 CPU、内存余量、磁盘和在途预留。按每页 32 条扫描，选择首个能容纳的任务。大任务可能被较小的任务越过。关闭资源调度时只取首个能力匹配项。
- 条件更新仍要求任务处于 `QUEUED`。领取成功才写入租约、执行策略、尝试信息及资源预留。支持心跳的构建初始租约为 90 秒，硬截止时间按构建时限加 300 秒计算。状态更新必须匹配当前租约，防止迟到结果覆盖新尝试。

## 6. 改动前后的验证

在仓库根目录执行 `bash tools/check.sh server`。修改检查事务、版本匹配或领取 SQL 时，优先核对以下用例。

| 风险 | 回归依据 |
| --- | --- |
| 版本排序、包含预发布、指定分支回退 | [GithubUpstreamVersionServiceTest](../../server/src/test/java/com/morningtider/spk/upstream/GithubUpstreamVersionServiceTest.java) |
| 错过时刻、旧查询迟到、重复检测 | [DsmPublishingFlowTest](../../server/src/test/java/com/morningtider/spk/repository/DsmPublishingFlowTest.java) 中的 `mixedScheduleEntriesSkipMissedTicksWithoutLosingTheirPhase`、`scheduledCheckMustNotRunAnEditedWorkflowWithAnOldResult` |
| 失败恢复预算、手动首跑、取消和旧修订 | [WorkflowRecoveryTest](../../server/src/test/java/com/morningtider/spk/upstream/component/WorkflowRecoveryTest.java)、[WorkflowToolchainMigrationTest](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowToolchainMigrationTest.java) |
| 同机资源竞争、全局限额、实例启动失败 | [BuildAdmissionTest](../../server/src/test/java/com/morningtider/spk/build/BuildAdmissionTest.java)、[ManagedPoolHttpTest](../../server/src/test/java/com/morningtider/spk/build/ManagedPoolHttpTest.java) |

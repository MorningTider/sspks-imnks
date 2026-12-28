# 流水线设计与故障恢复

[开发手册](README.md) · [平台架构](architecture.md) · [调度设计](scheduling-design.md) · [Worker 设计](worker-design.md) · [项目接入](../projects/usage.md) · [节点配置](../projects/configuration.md)

排查一次发布时，先确定运行 ID，再按节点 ID 找到对应的构建、尝试和制品。一次运行可以包含多个构建任务，同一个构建可以有多次尝试。运行摘要只展示部分关联信息，排查分支和矩阵时应读取每个节点的状态。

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

## 修订与运行快照

[保存定义](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)时，客户端携带的修订与当前记录不符会被拒绝。服务端忽略画布位置比较步骤。仅调整位置、日历或启停定时检查时可以沿用修订，改变步骤语义则生成新修订。多个入口可以共用一份定义，指定入口只能选择无前置依赖的根节点。

[入队](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowQueueing.java)时固定来源类型、引用、提交和排序后的附件列表，保存仓库地址、凭证引用、参数、触发入口、通知配置及实际执行步骤。满足条件时，工具链适配发生在写入运行快照之前。排查构建应读取该运行的步骤和配方修订，当前编辑器显示的配置可能已经变化。

快照有明确边界。它保留凭证 ID，不保存可供重放的凭证明文。构建与发布仍受当前资源、权限、文件完整性和策略约束。例如项目改为只允许原生应用后，校验阶段会检查安装包是否含容器配置。要使用修改后的步骤，应从新修订创建运行。重试旧节点会继续使用旧运行的图。

## 依赖、条件和输出

[编译器](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java)接受 1–24 个节点，要求节点 ID 唯一、前置节点存在、图无环，来源检测节点最多一个。旧定义中所有步骤均未声明 ID 和前置关系时，按保存顺序补成串行链。编译同时解析制品来源、草稿归属和祖先关系，检查值与文件绑定。画布坐标不参与依赖判定。

[运行时](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowTransitions.java)根据入口选出的分支、前置状态和入线条件计算可执行集合。未选入口的独占分支标为 `SKIPPED`。默认成功边不会在审批明确拒绝时触发。完成边 `FINISHED` 接受成功或失败，跳过不算完成。条件表达式要求其来源节点先成功。

| 汇合方式 | 何时执行 | 容易误判的情形 |
| --- | --- | --- |
| 普通节点未设置汇合策略 | 每条入线均匹配 | 互斥分支无法同时满足默认要求 |
| 显式 `ANY` | 任何一条入线匹配即可 | 记录选中的一条入线，其他分支不会因此自动取消 |
| 显式 `ALL` | 所有前置节点都已结束，至少一条匹配，其余匹配或为未激活的可忽略分支 | 某个输入已绑定所需值、文件等数据时，不能忽略其缺失 |
| 旧版 `MERGE` 非 `ALL` | 等所有前置节点结束，再检查是否至少一条匹配 | 与显式 `ANY` 的启动时间不同 |

例如条件为真时执行 A，为假时执行 B。汇合节点只需要确认选中的分支已经结束，可使用显式 `ALL`。如果它还绑定了 A 的输出，走 B 路径不会自动产生 A 的数据。应让两条路径分别提供可用输入，或将依赖 A 的操作放回 A 分支。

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

## 验收与发布边界

- `VERIFY_SPK` 检查文件、可选包标识与摘要、DSM 兼容性和部署限制，再调用自动验证。此节点接受 `PASSED` 和 `UNCOVERED`。后者说明缺少对应的验证覆盖，不能据此声称实际业务或设备验收已通过。
- [审批逻辑](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowReviews.java)区分普通流程决定和安装包审批。发布必须有同一草稿的肯定审批，明确拒绝会阻止该草稿发布。自动审批仍检查文件、来源策略、矩阵和适用的验收证据。
- [发布事务](../../server/src/main/java/com/morningtider/spk/upstream/component/WorkflowPublication.java)在准备依赖、核对文件后，再次确认取消状态、自动验证、矩阵和要求的实机证据。审批后证据过期仍会阻止发布。同批制品任一项发布失败，数据库事务回滚。事务不能撤销之前已发送的外部请求。

## 修改后如何验证

在仓库根目录运行 `bash tools/check.sh server`。重点核对以下回归场景。

- [发布与编排集成测试](../../server/src/test/java/com/morningtider/spk/repository/DsmPublishingFlowTest.java)覆盖条件分支、审批拒绝、共享构建取消和检查期间修订变化。
- [恢复规则测试](../../server/src/test/java/com/morningtider/spk/upstream/component/WorkflowRecoveryTest.java)覆盖补试间隔、次数与禁止重放的副作用。
- [自动验证测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowVerificationTest.java)和[设备验收测试](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowAcceptanceTest.java)覆盖证据失效、不同草稿隔离、多架构部分失败和取消。设备测试使用隔离替身，真实 DSM 行为仍需现场验收。

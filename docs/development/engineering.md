# 从一次运行理解工程

[开发首页](README.md) · [平台架构](architecture.md) · [工程规范](../../AGENTS.md) · [发布与回切](../releases/README.md)

面向首次接手的人和 AI。建议先在[本机试用环境](../getting-started/quickstart.md)跑一条合成项目，再用下面的记录和测试追踪实现。文中的 HTTP 路径用于定位控制器，管理员操作通过工作台完成。不要用生产库尝试改状态或重放租约。

## 先分清五种对象

| 对象 | 谁决定它 | 更新时的行为 |
| --- | --- | --- |
| 项目与流程定义 | 项目成员配置上游、触发、节点和连线 | 草稿可以反复修改，新运行取保存的定义 |
| 构建修订 | 经过审批的构建步骤，包含目标架构、镜像、工具和资源边界 | 后续版本可复用兼容的锁，改变输入需要按规则形成新修订 |
| 运行与节点 | 平台冻结一次候选和步骤，按前置条件推进 | 一个运行可以先后等待多个外部动作，不能用单个构建结果代表全部节点 |
| 构建任务与尝试 | 执行节点入队，成功领取对应一次尝试 | 任务可重试。租约、预留、日志和输出要核对本次尝试 |
| Worker 池与实例 | 平台算目标数，执行机上的管理进程创建和回收具体进程 | 池名可持续存在，实例名、凭据、PID 和临时目录属于本轮实例 |

例如一个仓库同时有后端和前端，分析器可以发现多个清单。维护者确认各自的工作目录、构建顺序、启动入口和目标架构。平台锁定每个步骤需要的工具，Worker 根据审批过的步骤执行。即使两个步骤共用一个脚本运行镜像，容器内的编译器也要分别检查。构建环境页的版本锁是历史修订的记录，在这里看到项目名不代表新项目要先登记同名模板。

## 沿一条请求读源码

```mermaid
flowchart LR
    UI["Vue 页面与 API 类型"] --> API["Controller 校验身份和请求"]
    API --> S["Service 校验业务约束"]
    S --> DB[("SQLite 配置、运行、任务")]
    DB --> Q["调度器读取候选"]
    Q --> P{"节点要执行构建吗"}
    P -->|是| T["任务队列和资源预留"]
    T --> W["Worker 领取、续租、执行"]
    W --> F["平台校验结果与文件"]
    F --> DB
    P -->|否| C["平台处理或等待外部结果"]
    C --> DB
    DB --> R["运行详情、审批与发布"]
```

从仓库根目录运行下列只读查询。默认 Java 包为 `server/src/main/java/com/morningtider/spk`，Mapper SQL 和初始化表在 `server/src/main/resources`。

```sh
rg -n 'resolveToolchain|readToolchains' web/src
rg -n 'class (ToolchainController|ToolchainCatalog|WorkflowAdaptation)' server/src/main
rg -n 'class (WorkflowQueueing|WorkflowExecution|WorkflowTransitions|WorkflowStateStore)' server/src/main
rg -n 'class (WorkerPoolDemand|WorkerPoolServiceImpl|BuildAdmission|BuildWorkerController)' server/src/main
rg -n 'def (spawn|run_pool|run_worker)|/claim|/heartbeat|/finish' worker/sspks/runtime
```

| 问题 | 第一个断点 | 下一步证据与测试 |
| --- | --- | --- |
| 预览选错版本 | [预览页面](../../web/src/pages/AdminBuildEnvironmentsPage.vue) 和 [工具目录解析](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCatalog.java) | 对照目标平台、约束、来源、出口、核验时间。复现用 `ToolchainCatalogTest` 和 `ToolchainCacheTest` |
| 换标签后工具没变 | [上游适配](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowAdaptation.java) | 先核对新提交是否真的改变了声明、旧锁是否满足、步骤是自动还是手工。看 `AutomaticToolchainFlowTest` |
| 到点没有创建运行 | [计划执行](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowScheduling.java) | 区分没有新候选、退避、并发占用、触发器停用和调度失败。[调度技术方案](scheduling-design.md) |
| 节点一直等待 | [运行执行器](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java) | 看运行快照、节点前置、人工审核、外部任务和回调。[节点设计与恢复](workflow-design.md) |
| 排队但没有进程 | [池需求](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolDemand.java) 和 [管理进程](../../worker/sspks/runtime/sspks_pool.py) | 核对主机在线、架构、目标数、上限、事件与真实 PID。看 `ManagedPoolHttpTest` |
| 有进程却未领取 | [资源准入](../../server/src/main/java/com/morningtider/spk/build/component/BuildAdmission.java) 和 [任务出口](../../server/src/main/java/com/morningtider/spk/build/component/WorkerRoutePolicy.java) | 逐项核对协议、并发、主机和 Docker 的可用量、部署授权、已有预留。看 `BuildAdmissionTest` 和 `NetworkRoutesTest` |
| 成功构建但套件源不可见 | [发布一致性](architecture.md#从构建结果到正式发布) | 依次核对组包、制品摘要、验收、审批、发布、渠道和 DSM 请求参数。[发布手册](../platform/publishing.md) |

### 在隔离副本关联运行和进程

取得[一致性备份](../operations/platform-backup.md)，指定副本路径运行以下示例。结果只列定位信息，避免打印凭据、原始配置与脚本。完成后的运行可能已清空当前构建关联。历史节点和多次尝试还要查看运行详情。

```sh
sqlite3 -readonly "$DATABASE_COPY" <<'SQL'
.headers on
.mode column
SELECT id, state, revision, next_step, build_id, artifact_id
  FROM upstream_workflow_runs ORDER BY created_at DESC LIMIT 5;
SELECT t.id AS task, t.state, t.pipeline_revision_id, c.attempt_id,
       c.queue_millis, r.memory_bytes, r.cpu_millis
  FROM spk_build_tasks AS t
  LEFT JOIN spk_build_attempt_claims AS c ON c.task_id=t.id
  LEFT JOIN spk_build_reservations AS r ON r.attempt_id=c.attempt_id
 ORDER BY t.queued_at DESC, c.claimed_at DESC LIMIT 10;
SELECT p.pool, p.mode, p.minimum, p.maximum, p.revision, p.last_seen,
       i.name, i.pid, i.retiring
  FROM spk_worker_pools AS p LEFT JOIN spk_worker_instances AS i ON i.pool=p.pool;
SELECT pool, at, action FROM spk_worker_pool_events ORDER BY id DESC LIMIT 10;
SQL
```

没有领取记录时先查调度，没有资源预留时核对资源调度是否启用以及尝试是否已经结束。数据库里有 PID 只能说明曾经上报过。还需对照主机最近同步、进程身份和退出事件。平台与执行机的时钟、毫秒时间戳和页面时区要先统一。

## 持续开发时怎样改动

### 扩展通用能力

1. 先用两份不同目录、标识和参数的样本写出需求。能用现有项目设置、节点参数或可信声明表达的差异，保留在相应配置中。禁止检查仓库名、包名或业务路径来选择实现。
2. 增加节点前定义输入来源、必填项、输出类型、连线条件、权限、超时和取消方式。说明重复执行的外部影响、重试条件与去重键。用旧运行快照验证新版本仍能读取。按[节点设计](workflow-design.md)定位编辑器、校验、持久化与执行代码。
3. 修改 Worker 协议时列出旧平台配新执行端、新平台配旧执行端两种行为。可选新字段有明确缺省意义。需要强约束的能力在领取前检查，不允许旧执行端静默忽略。新运行文件登记到 [runtime.list](../../worker/runtime.list)，检查原生发行包与容器构建上下文。
4. 修改存储前写清表、主键、唯一性、外键和记录保留期。初始化必须可以重复执行，SQL 写到同名 Mapper XML。用空库和升级副本分别验证。涉及审计或外部操作时，回滚与补偿须分别设计。
5. 修改前端同时检查第一次打开、空结果、无权限、加载中、超时、重试、切换目标后迟到的响应、未保存草稿和窄屏。监控图保留缺测断点和真实零值。页面刷新不能延长租约、重发审批或触发设备升级。

### 设计记录至少回答什么

把回答写进负责该能力的设计页。若改变两个以上模块的交接，更新流程图和时序图，再从本页或分区首页建立入口。

| 设计问题 | 需要留下的具体内容 |
| --- | --- |
| 为什么要改 | 可复现的旧行为、用户目标、成功条件和仍不支持的场景 |
| 谁保存什么 | 每个参与者能读写的对象，关联 ID，敏感字段去向和权限判定位置 |
| 按什么顺序 | 正常流程、并发冲突、超时、进程崩溃、重复通知和人工恢复路径 |
| 如何兼容 | 历史记录默认值、滚动切换限制、不可逆操作、备份和回切方法 |
| 如何验证 | 环境、最小样本、断言、测试入口、跳过项、上线后可观察的信号 |

### 提交前检查

```sh
git status --short
bash tools/check.sh docs
bash tools/check.sh server worker deploy web
git diff --check
```

首次准备依赖见[构建和测试](architecture.md#构建和测试)。涉及网络的单测用受控响应覆盖正常、超时、授权被撤、内容损坏和旧结果回退。真实网络和实机演练分别报告，注明版本、架构和验证范围。标签发布前核对远端分支和提交，按[发行手册](../releases/README.md)校验清单和恢复点。交接时写明还未验证的行为与下一步所需的具体条件。

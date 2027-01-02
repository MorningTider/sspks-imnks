# Worker 设计与实例生命周期

[平台架构](architecture.md) · [调度设计](scheduling-design.md) · [实例池配置](../operations/resources.md#接入受管实例池) · [构建环境](../operations/worker.md)

Worker 是实际执行构建任务的程序。它检查环境，向平台申请一项任务，在临时工作目录中准备输入、运行构建步骤、校验产物，最后回传结果。流水线的下一个节点由[编排器](workflow-design.md)决定。一次运行可以先后由不同 Worker 处理，节点间传递的文件必须声明为输入和输出，不能依赖上一台机器的临时目录。

本文以 HTTP 受管池为主。一个池对应一台已接入的构建主机。扩容会在这台主机创建新的执行身份、目录和操作系统进程。缩容可回收这些资源。物理 CPU、内存和虚拟机数量保持不变。接入多台主机需要分别部署管理器。

| 想确认的问题 | 核对入口 |
| --- | --- |
| 保存常驻数量后，为什么看到的进程数不同 | [数量决策与示例](#平台怎样确定本轮数量) |
| 两个进程能否同时执行两个版本 | [版本去重与并发](scheduling-design.md#3-选版本去重和并发)和[任务准入](scheduling-design.md#5-构建领取与容量) |
| 实例销毁时，凭证、容器和缓存各自怎样处理 | [身份和目录](#身份租约与工作目录)和[故障处理](#故障和回收) |
| 节点页、进程趋势和实例池趋势为何不同 | [进程采样](#进程采样) |

## 三种角色各管什么

| 角色 | 持有的状态 | 可以执行的动作 |
| --- | --- | --- |
| 平台 | 池策略和修订号、实例身份、任务租约、资源预留、事件和趋势 | 计算目标集合、授权注册、分配任务、拒绝过期结果、注销身份 |
| 主机管理器 | 管理凭证、子进程句柄、实例目录锁、主机及 Docker 采样 | 上报实况、为获准的实例生成凭证、创建进程、发起排空、回收资源 |
| 执行实例 | 自己的凭证、工作锁、当前尝试和租约 | 预检、领取一个任务、下载输入、构建、上传结果和续租 |

主机管理器主动访问平台。平台无需持有主机 SSH 登录密码。一个空池也需要运行管理器，否则平台收不到资源数据，无法唤醒实例。独立进程共享宿主账号、Docker 和磁盘，适合相同信任范围的任务。需要分隔不同信任范围时，应使用独立构建环境。

### 部署方式和池策略

| 部署方式 | 谁启动执行进程 | 如何调整数量 |
| --- | --- | --- |
| Java 本机执行 | [PythonBuildExecutor](../../server/src/main/java/com/morningtider/spk/build/scheduling/PythonBuildExecutor.java) 启动 Python，通过本机交换目录传递输入、采样与结果 | 由本机执行配置控制 |
| 独立 HTTP Worker | 同机或远程服务以已登记账号运行 | 按节点部署并配置独立凭证 |
| 静态池 `SPK_WORKER_POOL_MODE=fixed` | 主机监督进程读取预置成员目录，按静态清单启动 | 变更部署清单 |
| 受管池 `SPK_WORKER_POOL_MODE=managed` | 部署时只登记管理器。管理器按平台返回的成员集合创建和销毁子进程 | 在「Worker 与队列 → 调度配置 → 实例池策略」保存，平台与管理器均无需重启 |

受管池支持固定数量 `FIXED`、按需伸缩 `AUTO` 和排空 `DRAIN`。`FIXED` 也会动态创建和注销身份，数量由平台策略指定。更换部署方式或新增主机按[接入步骤](../operations/resources.md#接入受管实例池)操作。

## 从队列到实际进程

```mermaid
sequenceDiagram
    participant A as 管理员
    participant S as 平台
    participant M as 主机管理器
    participant W as 执行实例
    A->>S: 保存策略和当前修订号
    M->>S: 上报主机、进程、资源和能力
    S->>S: 核对租约和配额，写入目标身份
    S-->>M: 返回允许启动或保留的身份集合
    M->>S: 为新身份登记一次实例凭证
    S-->>M: 登记成功
    M->>W: 创建子进程，传递实例锁
    par 管理器持续同步
        M->>S: 上报本轮看到的 PID 和主机资源
    and 实例独立轮询
        W->>S: 工作区预检通过，尝试领取
        alt 取得构建租约
            S-->>W: 返回任务快照与本次租约
            W->>S: 续租，回传日志、结果与制品
        else 没有可领取任务
            S-->>W: 返回空，等待下一轮
        end
    end
    M->>S: 下一次同步，询问目标集合
    S-->>M: 从目标集合移除待排空实例
    M->>W: 停止领新任务，等待当前工作结束
    W-->>M: 退出并释放锁
    M->>S: 确认进程已退出
    S->>S: 确认无有效租约后注销身份
```

图中展示一次正常构建。管理器与实例独立访问平台，实例可能在管理器首次上报 PID 前完成预检。也可能在执行中收到排空指令，此时继续处理已有租约。管理器只补建目标集合中缺少且允许启动的成员。触发扩容的任务仍须通过[实际领取检查](scheduling-design.md#5-构建领取与容量)，等待期间可能已被取消或由其他主机领取。

管理器通常在每轮结束后等待 5 秒再同步。等待期间每 250 毫秒检查已发出排空信号的子进程。若确认退出，提前走原来的进程清点和上报流程。上报失败后按正常周期重试。预检、资源采样、网络请求和正在执行的任务都会影响总耗时。

| 接口 | 关键约束 |
| --- | --- |
| `GET /api/admin/builds/worker-pools`、`PUT /api/admin/builds/worker-pools/{pool}` | 加载池详情，按修订号更新。旧页面保存扩展字段缺失时保留已有值。冲突后重新读取 |
| `POST /api/worker/builds/pool` | 绑定管理身份和宿主标识，核对进程清单，返回本轮目标、缓存策略 |
| `POST /api/worker/builds/pool/provision` | 只接受所属池中尚未启动、未排空、未处于退避、没有在途任务的身份。服务端保存凭证哈希 |
| `POST /api/worker/builds/preflight` | 以执行身份上报工作区预检与资源。预检和管理器的主机同步分别记录 |
| `POST /api/worker/builds/image-preparations/claim`、`/api/worker/builds/image-preparations/{id}/finish` | 独立的镜像预热租约，和构建共用并发额度 |
| `POST /api/worker/builds/claim`、`/{id}/heartbeat`、`/{id}/finish` | 后两个路径同样以 `/api/worker/builds` 开头。以执行实例身份领取、续租和回传，过期尝试不能覆盖当前尝试 |

查看[池管理接口](../../server/src/main/java/com/morningtider/spk/build/controller/WorkerPoolController.java)、[主机上报接口](../../server/src/main/java/com/morningtider/spk/build/controller/PoolManagerController.java)、[执行接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java)和[实例表更新条件](../../server/src/main/resources/mapper/build/WorkerPoolMapper.xml)。

## 身份、租约与工作目录

| 作用范围 | 创建和使用方式 | 失效与回收 |
| --- | --- | --- |
| 主机与池 | `spk_worker_pools` 将池名与唯一的 `host_id` 摘要绑定。管理器读取私有目录中的管理凭证，取得目录排他锁 | 管理器停机后仍保留绑定和配置。相同池名不能由另一台主机直接接管 |
| 执行身份 | 平台在 `spk_worker_instances` 创建随机的 `wi-` 开头的名称。管理器建立权限为 `0700` 的实例目录、写入 `0600` 的独立凭证文件，完成登记后再创建子进程 | 排空期间禁止新任务。正常缩容须等主机确认进程消失且无有效租约，平台才删除身份及其凭证哈希 |
| 单次领取 | HTTP 客户端只提交租约 UUID。[WorkerLease](../../server/src/main/java/com/morningtider/spk/build/support/WorkerLease.java) 把已认证账号与 UUID 组合，在续租和提交时复核。兼容账号 `spk-worker` 保留原 UUID 格式 | 过期或被替换的尝试失去写入权。同一个任务 ID 不能代替当前租约 |
| 工作区 | 子进程继承实例目录锁。在 `sspks-worker-<范围摘要>` 下取得 `worker.lock`，预检并创建一次性的 `attempt-*` 目录后再申请任务 | 正常返回时清除本次临时目录。崩溃后若还有脚本持锁，回收器等待释放 |

[主机进程管理](../../worker/sspks/runtime/sspks_pool.py)负责登记、创建和清点。[工作区代码](../../worker/sspks/runtime/sspks_workspace.py)负责检查目录归属、清除该范围的遗留容器和验证磁盘。实例退出后，[回收器](../../worker/sspks/runtime/sspks_reclamation.py)在持锁状态下删除本地凭证，将目录移到同一文件系统的待清理区。后台清理重新核验原路径和容器标签后才删除。平台身份注销与磁盘清理分别确认，排查时要同时看销毁事件和待清理数量。

### 任务怎样执行

1. [Worker 入口](../../worker/sspks/runtime/worker.py)先尝试领取镜像预热任务。若没有取得预热任务，再带架构、流水线协议和执行额度申请构建。排空中的进程停止申请新租约。
2. 取得构建后按任务的固定输入选择源码、归档、镜像和步骤。平台按[本次任务需要的网络出口](../../server/src/main/java/com/morningtider/spk/build/component/WorkerRoutePolicy.java)裁剪并核验授权。管理员改策略不追改已经领取的执行快照。按任务类别分别回传脚本输出、应用载荷或 SPK。
3. 支持心跳的构建在开始时先续租。后台约每 2 秒检查进度，进度未变化且距上次成功不足 10 秒时跳过发送。续租失败、超过时限或被取消时按[租约规则](scheduling-design.md#租约和过期处理)收尾。执行完成后，仍在目标集合内的实例可以继续接单。

### 从预检到失败回传

```mermaid
flowchart TD
    A[领任务前检查 Git 归档、Docker、磁盘和内存] --> B{可用}
    B -->|否| C[上报故障，任务留在队列]
    B -->|是| D[领取固定提交和构建修订]
    D --> E[获取源码并核对提交或树]
    E --> F[验证锁定镜像与目标架构]
    F --> G[按当前步骤声明准备依赖并核验摘要]
    G --> O[协商过执行许可的 HTTP Worker 在首条命令前申请一次]
    O --> H[用实际目录创建容器，核对镜像身份]
    H --> I[启动容器，执行项目命令]
    I --> J{步骤成功}
    J -->|是| K[验证输出，提交缓存并继续下一步]
    J -->|否| L[保存诊断，不自动重放项目命令]
    E -->|失败| M[按宿主证据分类并回传]
    G -->|失败| M
    H -->|失败| M
    M --> N[服务端核对租约、阶段顺序和补试预算]
```

- [Git 取源](../../worker/sspks/sources/sspks_sources.py)按固定提交检查本地镜像、缓存和配置的 Git 策略。只允许符合策略的匿名公开仓库在临时传输失败时尝试官方归档，核对提交和树。需要真实 Git 提交的 BuildKit 步骤拒绝只有源码树的替代输入。Worker 探测 `git archive` 的实际能力。旧 Git 无 `--mtime` 时先按固定树导出，再由宿主 Python 逐项恢复提交时间，遇到符号链接不跟随目标。
- [容器准备](../../worker/sspks/build/sspks_containers.sh)用真实挂载创建容器。明确的目录未同步或守护进程拒绝连接时最多创建三次。结果不确定时立即停止，容器启动后不重放命令。持续挂载失败要求核对 Docker 文件共享及 Worker 临时目录。隔离 BuildKit 的本机端口尚未就绪时，只重试只读的 `buildx inspect --bootstrap`。实际下载同时验证所选出口和依赖可用性，纯离线步骤不探测公网。
- 只有宿主文件和失败类型能改变阶段码。Worker 将阶段日志与原始起始时间一起映射到失败类型。Docker 预检和归档错误必须有匹配的宿主标记且尚未生成本步骤的容器镜像证据。后续步骤不能把已经执行过的命令隐去并申请自动补试。回归见[执行前准备](../../worker/tests/test_build_preparation.py)与[容器及归档测试](../../worker/tests/test_build_worker.py)。

### HTTP Worker 失联与执行许可

- 仅当 HTTP Worker 领取时同时声明 `heartbeat` 和 `executionPermit`，平台才在同一事务写入 `spk_build_execution_permits` 待放行记录并在租约中返回 `executionPermit=true`。未协商时沿用旧协议。未获得明确许可的新版执行端只能准备输入，不得执行项目命令或报告成功。
- 首次执行步骤、直接配方和应用归档组包前，Worker 请求 `POST /api/worker/builds/{id}/execution-permit`。平台在队列锁下核对账号、任务、尝试、状态、心跳和硬时限，原子写入放行时间。重复请求、过期凭据和已被取消的任务无法放行。响应丢失时 Worker 停止执行，平台以已提交的放行记录为准。后续步骤沿用该尝试的许可。
- 心跳租约先于硬时限失效、没有产物且存在同一尝试的待放行记录时，调度才可把失联视为未执行。仍须通过原运行、输入、节点、间隔和次数检查。已放行、硬时限耗尽和无法确认执行状态的尝试不因失联重放。明确的宿主预检失败继续按原阶段判定。见[补试与人工恢复](../operations/build-recovery.md)。
- 申请执行许可前，Worker 再次核对工作区剩余空间和宿主可用内存。内存预留取本机设定和本次资源调度策略的较大值。无法取得有效采样时停止本次放行，只有明确的资源不足才进入资源补试。服务端核对同一尝试的失败阶段、未放行记录和空产物，沿用定时补试条件。资源调度开启时，领取和扩容预测都避让刚发生资源不足的宿主 30 秒。重新排队时间、上次失败租约和资源预留记录共同确定避让窗口，其他宿主仍须通过正常资源准入。回归见 `BuildAdmissionTest`。
- Docker 退出时由宿主读取容器状态和 `OOMKilled`，只接收与镜像证据同目录的固定终止标记。退出码或项目输出不能单独触发 OOM 处置。明确的容器超时或内存超限不会触发项目试构建回退。
- 回归入口为 `WorkerHttpConcurrencyTest`（并发与失效许可）、`WorkflowToolchainMigrationTest`（重复检查与原运行预算）和 `worker/tests/test_build_preparation.py`（未协商、响应丢失与宿主证据）。

## 进程采样

### 先看哪个数字

[节点页](../../web/src/components/WorkerPoolPanel.vue)按池区分三种读数。目标实例数取未排空的身份数，包含尚未拿到 PID 的成员。实际进程数取有 PID 的成员数，包含仍在排空的进程。繁忙实例数只统计有 PID 且持有效任务租约的成员。实例失联后，任务的有效租约仍可能占用全局额度。

| 读数 | 时点与保存方式 | 用途 |
| --- | --- | --- |
| 节点与实例 | 最近一次管理器同步，页面按所选频率读取。管理器失联时标记过期 | 判断当前有哪些 PID、是否排空 |
| 实例池与主机 | `spk_worker_pool_trend` 最多保留 60 个点。进程数或繁忙数变化时在本轮上报入样，数量稳定时两次写入至少间隔 60 秒 | 观察扩缩容与主机资源变化。频繁变化时 60 个点覆盖时间可能短于 1 小时 |
| 单个 Worker | 预检或构建心跳带回进程自身的采样，按身份保存在平台内存 | 查看解释器 CPU 与常驻内存，和主机、容器统计分开 |

例如页面每 2 秒刷新，管理器尚未完成下一轮时仍会读到相同的 PID。若趋势图中选中了较早的时间点，请核对[图表](../../web/src/components/ResourceTrends.vue)中的采样时间与最新时间，按 Esc 解除固定。页面刷新间隔只控制读取频率。

### 单个执行进程怎样采样

每个 Worker 在自己的解释器内维护两次采样之间的进程 CPU 时间与单调时钟差值，两者相除再乘 100 得到 CPU 百分比。第一次预检从采样器初始化开始计时，单个逻辑核满载为 100%。Linux 读取 `/proc/self/status` 的 `VmRSS`，macOS 读取 Mach 的 `resident_size`，统一上报字节。两项只覆盖 Python 执行进程本身，排除子进程和容器。主机与 Docker 统计仍可跨实例共享缓存，进程读数只保存在本实例中。

受管、固定池和独立 HTTP Worker 在预检及有效构建心跳中附带可选的 `processSample` 表单字段。它与 `resources` 分开，旧服务可以忽略。执行中由采样线程准备数据，续租线程每份最多取一次，超过 30 秒的待发送读数丢弃。本机模式将同样的 JSON 原子发布为 `process.json`，服务端读取时移走。某项无法采集则传 `null`，两项都缺失则不发。无效进程样本不阻塞预检、续租或排空，也不改变任务准入。

`GET /api/admin/builds/workers` 按认证身份返回升序的 `processTrend`。每个点包含平台接收时间 `at`（毫秒）、`cpuPercent` 和 `rssBytes`。同一分钟保留最新点，末项就是最近一次进程读数。没有新读数的心跳只更新在线状态，超过 90 秒的读数按过期处理。每个身份在内存中最多保存 60 个有采样的分钟，不填补缺口，不写数据库。注销受管身份或平台重启会清空趋势。旧版 Worker 仍能执行任务，升级后才会产生新读数。

## 平台怎样确定本轮数量

### 保存策略时

[策略表单](../../web/src/utils/useWorkerPoolPolicy.ts)携带上次读取的修订号。平台在队列写事务中检查修订、记录事件、执行下表的调整并更新修订号。两个管理员从同一修订开始编辑时，后提交的一方会收到 `BUILD_POLICY_CONFLICT`，需要读取新修订后再合并自己的修改。轮询不会覆盖未保存的草稿。

| 修改 | 本次保存能做的事 | 下一步 |
| --- | --- | --- |
| 下调上限、下调固定数量或选择排空 | 先选空闲且最久未使用的成员，将超过新上限的身份标为排空。必要时也标记繁忙成员，只禁止新领取 | 管理器同步后发起排空，等待既有任务结束 |
| 保持 `AUTO` 并手动下调常驻数 | 优先执行上限调整。若管理器在线、有本次运行期间的主机报告、没有匹配的构建或预热候选，则继续选有 PID 且无有效租约的多余实例排空，跳过空闲窗口和缩容冷却 | 保留新常驻数所需的运行进程。最多再排空常驻减量扣除上限调整已排空的数量。没有满足条件的成员时，下一轮按通常策略评估 |
| 增加常驻数或固定数量 | 保存新目标，保留原有排空任务 | 每轮同步检查主机余量，最多新增一个身份。排空中的成员仍占主机名额 |
| 只提高上限或修改伸缩时间 | 更新允许的范围与时间，不会直接创建进程 | 新的持续需求窗口从后续同步计算。单纯保存配置不会跳过原有冷却期 |

例如原常驻 2、上限 4、实际有 3 个空闲进程。把常驻调为 1、上限调为 2 后，上限调整已经排空 1 个实例，本轮不再重复扣减。目标数先到 2，实际数要等管理器确认退出才到 2。剩余的弹性实例按自动缩容规则处理。若原来只有 2 个空闲进程且没有待领任务，同时做上述调整，则只需按常驻减量排空 1 个，目标直接到 1。

### 管理器上报时

```mermaid
flowchart TD
    A["核对宿主并同步 PID、租约、异常与排空进度"] --> B{"未排空身份少于常驻或固定目标？"}
    B -->|是| C{"有空余名额且主机资源允许？"}
    C -->|是| D["新增一个身份，受启动退避约束"]
    C -->|否| W["记录等待原因"]
    B -->|否| E{"自动模式？"}
    E -->|否| R["返回可保留或启动的身份集合"]
    E -->|是| F{"未达上限且预测到可领取的任务？"}
    F -->|是| G{"首个实例或扩容窗口和冷却均达标？"}
    G -->|是| D
    G -->|否| W
    F -->|否| H{"超过常驻数、冷却结束且有空闲达标进程？"}
    H -->|是| I["排空最久未使用的一个空闲实例"]
    H -->|否| R
    D --> R
    W --> R
    I --> R
```

- **先核实主机。** 在写事务内处理进程清单。管理器心跳超过 45 秒未更新，受管身份不能领取新任务。恢复后重新计算持续需求时间。
- **再判断启动条件。** 补常驻和固定名额都需检查主机与 Docker 的预检、CPU、内存、磁盘和已有预留。缺测或资源不足时暂停新启动。空闲进程本身不占构建并发名额。
- **预测弹性需求。** 池为空时有可执行任务即可申请首个实例。继续扩容要求开启资源调度、现有可用成员均忙、有匹配积压和足够额度。记录短期任务键，减少多个池为同一项任务同时启动。详见[资源预算和候选选择](scheduling-design.md#5-构建领取与容量)。
- **回收弹性实例。** 自动缩容只选择有 PID 且没有有效租约的成员。首次看到 PID、PID 变化、领取任务和同步时仍忙都会更新 `last_busy`。空闲时长从最近记录计算。创建或发起排空会更新 `changed_at`，作为后续伸缩冷却的起点。

新池默认采用自动模式，常驻 0、最大 2。继续扩容需持续等待 15 秒，扩容冷却 30 秒，缩容冷却 180 秒，连续空闲阈值 600 秒。单池最多 16 个实例。管理员保存的值优先。**最大实例数只限制进程数量**，每个实例同时持有一个有效任务，实际并发还受全局上限、启用资源调度时的单机上限和资源余量限制。

决策实现见 [WorkerPoolServiceImpl](../../server/src/main/java/com/morningtider/spk/build/service/impl/WorkerPoolServiceImpl.java)、[需求预测](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolDemand.java)和[实际领取检查](../../server/src/main/java/com/morningtider/spk/build/component/BuildAdmission.java)。

## 故障和回收

| 观察到的现象 | 处理过程和可核对的证据 |
| --- | --- |
| 管理器在线，资源采样失败 | 仍能接收排空指令。暂停新进程启动，资源阻塞本身不消耗启动重试次数 |
| 新进程未启动或空闲时意外退出 | 单独撤销异常成员的凭证，默认启动时限 60 秒、最多重试 3 次。重试间隔从 5 秒开始翻倍，上限 300 秒。稳定运行 60 秒后重置连续失败次数。重试用完后销毁旧身份，若同轮需要替代则推迟 30 秒启动新身份 |
| 构建中与平台断开 | 支持心跳的构建使用 90 秒滚动租约。Worker 约 70 秒未续租成功会请求中止本地工作，服务端另有构建预算加 300 秒的硬截止。镜像预热使用单独的领取与结束接口 |
| 实例消失但任务仍有租约 | 先停止派单，等租约结束或任务正常结束再注销。仅凭进程列表缺少 PID 不足以判定任务可以重发 |
| 工作区磁盘数据无法读取 | 管理器报告 WORKSPACE_UNAVAILABLE，省略未知的剩余字节数并暂停创建，继续上报现存进程，接收排空指令。磁盘恢复后重新评估 |
| 宿主机更名或调整安装路径 | 受管实例按用户 ID、原始工作区路径及账号标识归属。移入待回收区和实际删除前分别验证并取得工作锁。仅回收能核实来源的历史目录，标签不明时保留现场并记录清理异常 |
| 排空后进程迟迟不退出 | 检查在途租约。无任务后从排空和最近忙碌时间的较晚者起算，达到启动超时阈值后记录「排空超时」。不会以超时告警代替退出确认 |
| 缩容后磁盘没有立即减少 | 检查目录锁、清理异常和待清理数量。Docker 暂不可用时保留待清理项，后续重试。共享缓存按容量与保留天数单独处理 |
| 平台显示零实例 | 结合主机心跳、池模式和队列判断。共享缓存、Docker 镜像、已发布制品与审计记录有自己的保留规则，零实例不意味着这些文件都被删除 |

管理器正常排空使用 `SIGUSR1`，强制停止进程与正常排空的行为不同。恢复时通过目录锁区分存活进程与失效目录，不能根据旧 PID 文件直接终止宿主上的进程。平台保存的趋势和累计计数用于回顾，当前资源详情依赖管理器近期采样。

对应实现包括[实例健康状态](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolHealth.java)、[本机进程管理](../../worker/sspks/runtime/sspks_pool.py)、[租约通信](../../worker/sspks/runtime/sspks_transport.py)和[资源回收](../../worker/sspks/runtime/sspks_reclamation.py)。

## 原生迁移验收的还原边界

`check_hooks` 在包装前核对原始脚本。`stage_hooks` 仅从绑定的源码归档复制允许的钩子，拒绝重复项、链接和过大文件。最终 SPK 以原脚本核对来源，并在只读挂载中执行实际交付的安装入口。普通服务和 HTTP 业务探针以无程序的目标路径调用升级中的安装前脚本。

原生迁移应用在 `preupgrade` 后保存状态并销毁旧应用容器。新的普通账号容器不挂载任何程序树，按可信依赖声明将私有目录隔离。正常升级和中断后重装分别使用独立状态副本。重装从旧库的单事务恢复副本开始，不继承升级分支的写入。直接运行安装钩子后核对迁移记录、保护文件、启动和旧样本读回。任何钩子失败都阻止后续放行，禁止在宿主上执行候选脚本。

最终实包验收保留最新发布基线。若其迁移数与目标相同，另从较旧正式包中找出最近的不同结构，要求其摘要和迁移数与交付回执的最近较小起点匹配。不能以同结构重放替代。回归覆盖 `test_accept_runtime`、`test_verify_schema_upgrade`、`test_probe_profiles` 与 `test_acceptance`。

`verify_schema_upgrade.run_pair` 仅在最终验收时启用还原。独立文件保存 PostgreSQL 自定义归档和应用状态流，临时文件由 Worker 持有，任务结束即关闭。应用无权访问宿主文件。先停应用并退出原有两层容器上下文，再使用新数据库和新应用容器。禁止复用容器标识。恢复前核对两份摘要，数据库按单事务导入。状态流只接收相对路径的普通文件和目录，禁止链接、特殊文件和路径穿越。恢复后重新生成确定性归档比对摘要，再执行同版本启动、健康检查、样本读回和迁移记录检查。

仅验收入口复用正式队列和审批过的配方，使用独立的入口与运行修订，避免命中正式定时任务的去重和版本预约。服务端核对保存的修订和依赖图，在查询候选后再次检查修订。运行快照只保留允许的构建节点和唯一校验节点。生产调度、原配置和历史证据保持原样。回归入口为 `WorkflowAutoVerifyTest`、`test_verify_schema_upgrade` 和 `test_acceptance`。

## 如何验证一次变更

- [进程采样测试](../../worker/tests/test_worker_monitor.py)覆盖 RSS、CPU 时间差、缺测与旧协议重试。[节点监控测试](../../server/src/test/java/com/morningtider/spk/build/component/BuildEnvironmentMonitorTest.java)核对同机不同身份、时间戳和容量上限。[本机交换测试](../../server/src/test/java/com/morningtider/spk/build/scheduling/PythonResourceSampleTest.java)验证读数只消费一次。
- [池 HTTP 回归](../../server/src/test/java/com/morningtider/spk/build/ManagedPoolHttpTest.java)覆盖从零启动、跨主机拒绝、资源压力、启动退避、策略冲突和退出后注销。改动手动缩容时看 `loweringResidentFloorDrainsIdleProcessAndSamplesConfirmedExitImmediately`、`simultaneousLimitReductionDoesNotDoubleCountOrDrainBurstCapacity` 和 `reducingFloorKeepsCapacityForQueuedAndLeasedWork`。
- [需求预测测试](../../server/src/test/java/com/morningtider/spk/build/WorkerPoolDemandTest.java)覆盖预热、架构匹配和跨池额度。[进程测试](../../worker/tests/test_managed_pool.py)验证真实 PID、忙闲排空、退出提前同步、失败退避和目录锁。[缓存测试](../../worker/tests/test_shared_cache.py)检查并发写入与共享资源保留。[监控组件测试](../../web/tests/workerResources.test.mjs)核对节点和曲线展示。
- 实机复核用独立测试库和回环端口。固定平台 PID，记录管理器 PID 与每次实例身份。在零常驻时提交一个可用的镜像预热任务，等它完成并缩回零。把常驻调成 2，再降为 1，最后排空。应能看到不同 PID、不同实例身份、退出后身份注销及清理完成。
- 上一步验证动态创建与回收。要验证负载触发第二实例，还须保持常驻为 0，让首个实例持续忙碌，再加入第二项兼容任务。确认超过扩容窗口后出现新 PID，两个任务在同一时间段持有不同租约。另测资源不足、不同架构以及跨主机竞争时不会超额领取。

## 网络清单和镜像预热

管理员在 `/api/admin/platform/settings/network/catalog` 读取和更新仓库、镜像站及无凭据代理。首次保存前读取部署值。更新校验修订、域名、数量和在用引用，按内容摘要发布不可变的私有文件。数据库事务确认后新租约才会引用它。服务重启时按数据库校验并恢复当前副本。已领取的任务保留原副本，清理前需要确认无旧租约。

Worker 只接收清单摘要和所需的出口标识，在任务上下文中检查本机副本的权限、属主、长度、摘要和允许的字段。缺失、内容损坏或标识未获授权均停止。没有摘要的旧租约继续使用部署配置。跨站读取重新建立认证会话，有序备用只遍历一层，用户脚本不参与网络重试。

平台在入队前将显式标签解析为唯一的目标平台清单，校验摘要和架构，切站后继续使用已确定的摘要。队列、重试和流水线仍按固定引用工作。回归入口为 `NetworkCatalogTest`、`ImageMirrorRoutesTest`、`ImageTagResolverTest`、`test_network_catalog.py` 和 `test_network_routes.py`。

## 依赖源清单与下载顺序

已批准的 BuildKit 修订可同时使用固定依赖归档及受管 pnpm 输入。服务端仅对符合工具锁、项目环境、基础镜像、Worker 授权和输入类型要求的步骤下发对应下载策略。Worker 核对固定归档后才允许为该步骤准备 pnpm 输入，固定归档保留在 `/dependency-cache`，另一个目录通过 `/sspks-pnpm` 只读传入冻结安装。两者不共享写入路径。动态输入、回放、纯组包和未授权步骤不增加下载权限。回归用例见 `NetworkRoutesTest` 和 `test_auto_dependencies`。

平台在同一次查询中读取目录与出口。旧版目录继续按部署清单核对，读取时补齐各用途的默认源，首次保存时才生成 `format=2` 完整快照。此后以数据库记录为准，预置来源标记仅供展示。地址按生态去重，默认标识 `@official` 按生态隔离，其他标识全局唯一。只改默认地址且没有配置显式顺序时，平台为该用途生成继承代理的出口，平台查询、后台巡检和 Worker 下载使用一致的目标。停用或删除默认行必须保留替代出口，Maven 主源和校验源的实际主机不能重合。

管理员在 `dependency-sources/catalog` 保存时须提交当前目录修订、摘要、`policyRevision` 和完整的 `groups`。同一事务锁定原策略，校验当前修订及所有引用，按内容摘要写入独立的私有文件。出口有变动时同步递增策略修订，失败回滚数据库。只调整优先级可用 `dependency-sources` 单独保存出口。文件存在不代表已经生效，重启按数据库恢复当前副本。部署指纹变化后管理员重新核对，不能自动补回已删条目。回归覆盖 `DependencyCatalogTest`、`AutoVerifyFlowTest` 和 `worker/tests/test_dependency_catalog.py`。

HTTP Worker 在构建和探测领取时通过 `dependencyCatalogV2=true` 声明能力，本地执行器使用 `dependency-catalog-v2` 标记。旧版标记继续保留。原快照可继续使用，新版完整快照只有支持该协议的执行端可以领取。

Worker 声明支持受管目录后才能领取需要该能力的任务。租约保留部署指纹，受管任务另带 `managedCatalog`。Worker 核对本地副本和来源，按完整策略隔离缓存。旧租约按原部署指纹执行。版本查询留在平台，Worker 仅接收下载组。NuGet 以路径区分 V3 元数据和包文件，传输统计与冷却按类型分别维护。旧报告缺少类型时保留按站点汇总的标记。私有链接绑定原基址，带认证的仓库使用 Worker 本机凭据。

[依赖验证](../operations/dependency-sources.md#指定-worker-验证文件)使用独立的进程内任务。任务身份包含管理员、执行账号、生态、出口、代理、策略修订、目录摘要和时限。切页后按管理员和当前配置查询，不会重新提交。空闲 HTTP Worker 轮询自己的任务，只能领取单一授权来源的内置样本。租约和首次回执绑定执行账号，过期、重复或变更配置后的回执无效。平台重启后不重放进行中的验证。回归入口为 `DependencySourcesApiTest`、`worker/tests/test_dependency_routes.py` 和 `web/tests/browser/dependency-catalog.mjs`。

每个出口在一次遍历中最多尝试一次，剩余超时由后续出口分摊。切换前丢弃未完成的临时文件。可恢复错误按顺序切换，证书、授权、重定向和摘要异常停止。回归入口包括 `DependencyCatalogTest`、`DependencyFileVerifierTest`、`DependencySourcesApiTest`、`WorkflowToolchainMigrationTest`、`test_dependency_catalog.py` 和 `web/tests/browser/dependency-catalog.mjs`。

### npm 和 pnpm 元数据兼容性

构建协议沿用已批准的版本 20。HTTP Worker 通过 `buildkitPnpmRevisions` 申报已授权的修订 ID，本地交换目录写入 `buildkit-pnpm-revisions`。两端均使用逗号分隔的精确 ID，最多 32 个。服务端仅对匹配的修订在分页前校验 pnpm 目录兼容性，领单时再次检查项目环境快照、基础镜像、工具锁和已有输入。仅下发本次所需的出口组，允许声明的 wheel 使用独立挂载。旧客户端不申报时沿用原行为。

Worker 对[冻结安装](../operations/dependency-sources.md#buildkit-冻结安装)再核对获准的修订和固定 Git 树。临时 Dockerfile 保留构建上下文的忽略规则和用户设置，安装进程只访问该次只读快照的回环服务。基于脚本的构建和 Python 子进程共用 PATH 包装。缓存作用域含项目、修订、架构、信任边界，试建还要匹配前次成功的候选镜像和组成来源。整轮证据校验通过后才提升试建缓存，回退仍隔离。回归见 `test_auto_dependencies`、`test_metadata_recovery`、`test_buildkit_pnpm_client`、`test_pnpm_metadata_cache`、`test_shared_cache`、`test_project_trial`。

Worker 在下载依赖时按[当前租约的出口顺序](../operations/dependency-sources.md#npm-和-pnpm-元数据自动切换)处理元数据。检查对象是本次实际响应的来源、包坐标和所需字段，选择逻辑与上游项目名、仓库地址无关。

1. 对已授权的匿名公共镜像，检查 npm 和 pnpm 所选版本的发布地址。识别镜像改写到自身且不符合当前多源规则的地址，pnpm 还检查锁定版本及对应发布时间是否齐全。
2. 遇到可恢复的不兼容响应，丢弃该份元数据，按策略重取同一请求。重取共用步骤截止时间和数据量预算。禁止把不同响应的摘要、发布时间或下载地址拼成一份发布记录。Worker 不创建新的流水线运行、不改写锁文件或全局出口配置。
3. 保留包身份、锁定摘要、TLS、认证和跳转校验。禁止把未知地址当作本镜像改写，禁止通过此路径将显式绑定的私有地址或凭据转交其他来源。无法取得兼容记录时终止依赖准备。

回归时用合成响应分别覆盖首选镜像改写、备用镜像缺少字段、末项可用和无可用项。对身份、摘要错误和未授权地址，断言不会借用下一来源掩盖错误。正式运行时关联同一构建的 `[dependency-repair]`、`[dependency-retry]` 与成功尝试的阶段记录，核对固定提交、SPK 摘要与包内运行回执。传输成功次数只说明请求情况。

# Worker 设计与实例生命周期

[平台架构](architecture.md) · [调度设计](scheduling-design.md) · [实例池配置](../operations/resources.md#接入受管实例池) · [构建环境](../operations/worker.md)

本文以 HTTP 受管池为主。一个池对应一台已接入的构建主机。扩容时创建的是本机执行进程、独立身份和工作目录。平台不会采购主机、创建虚拟机或增加物理内存。多台主机需要分别部署管理器。

## 三种角色各管什么

| 角色 | 持有的状态 | 可以执行的动作 |
| --- | --- | --- |
| 平台 | 池策略和修订号、实例身份、任务租约、资源预留、事件和趋势 | 计算目标集合、授权注册、分配任务、拒绝过期结果、注销身份 |
| 主机管理器 | 管理凭证、子进程句柄、实例目录锁、主机及 Docker 采样 | 上报实况、为获准的实例生成凭证、创建进程、发起排空、回收资源 |
| 执行实例 | 自己的凭证、工作锁、当前尝试和租约 | 预检、领取一个任务、下载输入、构建、上传结果和续租 |

主机管理器主动访问平台。平台无需持有主机 SSH 登录密码。一个空池也需要运行管理器，否则平台收不到资源数据，无法唤醒实例。独立进程共享宿主账号、Docker 和磁盘，适合相同信任范围的任务。需要分隔不同信任范围时，应使用独立构建环境。

**先区分部署模式和池策略。** `SPK_WORKER_POOL_MODE=fixed` 使用部署时准备的静态身份。`managed` 才由平台管理身份和进程。在受管池内，管理员仍可以选择固定数量 `FIXED`、按需伸缩 `AUTO` 或排空 `DRAIN`。工作台调整策略无需重启服务。更换部署模式或登记新主机需要配置管理器。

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
    W->>S: 预检并请求任务
    S-->>W: 发放任务及租约，或返回空
    W->>S: 续租、日志、结果与制品
    M->>S: 报告 PID 和资源变化
    S-->>M: 从目标集合移除待排空实例
    M->>W: 停止领新任务，等待当前工作结束
    W-->>M: 退出并释放锁
    M->>S: 确认进程已退出
    S->>S: 确认无有效租约后注销身份
```

管理器通常每隔 5 秒发起一轮同步。平台维护的是一组实例名。管理器对比返回的目标集合与本地存活进程，只创建缺少的成员，避免每次心跳都重复拉起。某个任务促成了扩容，也仍须在实际领取时重新竞争。任务可能已取消或被其他主机领取。

| 接口 | 关键约束 |
| --- | --- |
| `GET /api/admin/builds/worker-pools`、`PUT /api/admin/builds/worker-pools/{pool}` | 加载池详情，按修订号更新。旧页面保存扩展字段缺失时保留已有值。冲突后重新读取 |
| `POST /api/worker/builds/pool` | 绑定管理身份和宿主标识，核对进程清单，返回本轮目标、缓存策略 |
| `POST /api/worker/builds/pool/provision` | 只接受所属池中尚未启动、未排空、未处于退避、没有在途任务的身份。服务端保存凭证哈希 |
| `POST /api/worker/builds/claim`、`/{id}/heartbeat`、`/{id}/finish` | 后两个路径同样以 `/api/worker/builds` 开头。以执行实例身份领取、续租和回传，过期尝试不能覆盖当前尝试 |

查看[池管理接口](../../server/src/main/java/com/morningtider/spk/build/controller/WorkerPoolController.java)、[主机上报接口](../../server/src/main/java/com/morningtider/spk/build/controller/PoolManagerController.java)、[执行接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java)和[实例表更新条件](../../server/src/main/resources/mapper/build/WorkerPoolMapper.xml)。

## 进程采样

每个 Worker 在自己的解释器内维护两次采样之间的进程 CPU 时间与单调时钟差值，两者相除再乘 100 得到 CPU 百分比。第一次预检从采样器初始化开始计时，单个逻辑核满载为 100%。Linux 读取 `/proc/self/status` 的 `VmRSS`，macOS 读取 Mach 的 `resident_size`，统一上报字节。两项只覆盖 Python 执行进程本身，排除子进程和容器。主机与 Docker 统计仍可跨实例共享缓存，进程读数只保存在本实例中。

受管、固定池和独立 HTTP Worker 在预检及有效构建心跳中附带可选的 `processSample` 表单字段。它与 `resources` 分开，旧服务可以忽略。执行中由采样线程准备数据，续租线程每份最多取一次，超过 30 秒的待发送读数丢弃。本机模式将同样的 JSON 原子发布为 `process.json`，服务端读取时移走。某项无法采集则传 `null`，两项都缺失则不发。无效进程样本不阻塞预检、续租或排空，也不改变任务准入。

`GET /api/admin/builds/workers` 按认证身份返回升序的 `processTrend`。每个点包含平台接收时间 `at`（毫秒）、`cpuPercent` 和 `rssBytes`。同一分钟保留最新点，末项就是最近一次进程读数。没有新读数的心跳只更新在线状态，超过 90 秒的读数按过期处理。每个身份在内存中最多保存 60 个有采样的分钟，不填补缺口，不写数据库。注销受管身份或平台重启会清空趋势。旧版 Worker 仍能执行任务，升级后才会产生新读数。

## 平台怎样确定本轮数量

1. **核对实况。** 在写事务内同步 PID、失败、租约和排空进度。管理器心跳超过 45 秒未更新时，受管身份不能申请新任务。恢复后重新计算持续排队时间。
2. **收紧策略。** 降低上限或排空时，立即禁止超出的实例领取新任务，优先选择空闲且最久未使用的成员。正在排空的成员在退出前仍占实例名额。自动模式下只降低常驻数时，超出常驻数的成员仍按空闲规则回收。
3. **补足常驻。** 检查主机和 Docker 预检、CPU、内存、磁盘和已有预留。采样缺失或资源不足时暂停新启动。固定数量和常驻数是目标值，资源保护生效时实际数量可以较低。
4. **按需求扩容。** 先匹配镜像预热或构建任务的架构、协议、预算与队列期限。池为空且任务可执行时，可立即创建第一名成员。继续扩容要求开启资源调度、现有可用成员均忙、有匹配的积压和足够额度。平台记录短期任务键，减少多个池为同一项任务同时启动。每轮最多新增一个身份。
5. **按空闲缩容。** 没有新增需求、缩容冷却已结束、数量超过常驻值时，每轮选择一个已经启动、无有效租约且连续空闲达标的成员。首次观察到 PID 或 PID 变化会重置空闲计时，启动耗时不算空闲。

新池默认采用自动模式，常驻 0、最大 2。继续扩容需持续等待 15 秒，扩容冷却 30 秒，缩容冷却 180 秒，连续空闲阈值 600 秒。单池最多 16 个实例。管理员保存的值优先。**最大实例数只限制进程数量**，每个实例同时持有一个有效任务，实际并发还受全局上限、启用资源调度时的单机上限和资源余量限制。

例如，池上限为 4，全局构建上限为 2。两个实例在执行构建时第三项任务入队，即使 CPU 空闲也不能越过全局额度。如果两个实例已创建但一个没有任务，先由空闲实例尝试领取。排查时先读池的调度原因，再查[任务准入](scheduling-design.md)。

决策实现见 [WorkerPoolServiceImpl](../../server/src/main/java/com/morningtider/spk/build/service/impl/WorkerPoolServiceImpl.java)、[需求预测](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolDemand.java)和[实际领取检查](../../server/src/main/java/com/morningtider/spk/build/component/BuildAdmission.java)。

## 故障和回收

| 观察到的现象 | 处理过程和可核对的证据 |
| --- | --- |
| 管理器在线，资源采样失败 | 仍能接收排空指令。暂停新进程启动，资源阻塞本身不消耗启动重试次数 |
| 新进程未启动或意外退出 | 单独处理异常成员。重试间隔从 5 秒开始翻倍，上限 300 秒。超过策略次数后销毁旧身份。仍需要替代时，替代身份延迟启动，避免反复拉起 |
| 构建中与平台断开 | 支持心跳的构建使用 90 秒滚动租约。Worker 约 70 秒未续租成功会请求中止本地工作，服务端另有构建预算加 300 秒的硬截止。镜像预热使用单独的领取与结束接口 |
| 实例消失但任务仍有租约 | 先停止派单，等租约结束或任务正常结束再注销。仅凭进程列表缺少 PID 不足以判定任务可以重发 |
| 工作区磁盘数据无法读取 | 管理器报告 WORKSPACE_UNAVAILABLE，省略未知的剩余字节数并暂停创建，继续上报现存进程，接收排空指令。磁盘恢复后重新评估 |
| 宿主机更名或调整安装路径 | 受管实例按用户 ID、原始工作区路径及账号标识归属。移入待回收区和实际删除前分别验证并取得工作锁。仅回收能核实来源的历史目录，标签不明时保留现场并记录清理异常 |
| 缩容后磁盘没有立即减少 | 先检查进程、租约和目录锁。管理器取得锁后删除本地实例凭证，将目录移入待回收区，再异步清理对应容器和目录。Docker 暂不可用时保留待清理项，后续重试 |
| 平台显示零实例 | 结合主机心跳、池模式和队列判断。共享缓存、Docker 镜像、已发布制品与审计记录有自己的保留规则，零实例不意味着这些文件都被删除 |

管理器正常排空使用 `SIGUSR1`，强制停止进程与正常排空的行为不同。恢复时通过目录锁区分存活进程与失效目录，不能根据旧 PID 文件直接终止宿主上的进程。平台保存的趋势和累计计数用于回顾，当前资源详情依赖管理器近期采样。

对应实现包括[实例健康状态](../../server/src/main/java/com/morningtider/spk/build/component/WorkerPoolHealth.java)、[本机进程管理](../../worker/sspks/runtime/sspks_pool.py)、[租约通信](../../worker/sspks/runtime/sspks_transport.py)和[资源回收](../../worker/sspks/runtime/sspks_reclamation.py)。

## 如何验证一次变更

- [进程采样测试](../../worker/tests/test_worker_monitor.py)覆盖 RSS、CPU 时间差、缺测与旧协议重试。[节点监控测试](../../server/src/test/java/com/morningtider/spk/build/component/BuildEnvironmentMonitorTest.java)核对同机不同身份、时间戳和容量上限。[本机交换测试](../../server/src/test/java/com/morningtider/spk/build/scheduling/PythonResourceSampleTest.java)验证读数只消费一次。
- [池 HTTP 回归](../../server/src/test/java/com/morningtider/spk/build/ManagedPoolHttpTest.java)覆盖从零启动、跨主机拒绝、资源压力、启动退避、策略冲突和退出后注销。[需求预测测试](../../server/src/test/java/com/morningtider/spk/build/WorkerPoolDemandTest.java)覆盖预热、架构匹配和跨池额度。
- [进程测试](../../worker/tests/test_managed_pool.py)覆盖目录锁、子进程异常和清理。[缓存测试](../../worker/tests/test_shared_cache.py)检查并发写入与共享资源保留。
- 实机复核用独立测试库和回环端口。固定平台 PID，记录管理器 PID 与每次实例身份。在零常驻时提交一个可用的镜像预热任务，等它完成并缩回零。把常驻调成 2，再降为 1，最后排空。应能看到不同 PID、不同实例身份、退出后身份注销及清理完成。
- 上一步验证动态创建与回收。要验证负载触发第二实例，还须保持常驻为 0，让首个实例持续忙碌，再加入第二项兼容任务。确认超过扩容窗口后出现新 PID，两个任务在同一时间段持有不同租约。另测资源不足、不同架构以及跨主机竞争时不会超额领取。

# 平台配置排查与迁移清单

> **历史记录**　本文保留当时的设计、进度或验收结果。当前操作请查阅[使用手册](../../README.md)。

最初排查基于 2026-12-15 的 `b93848c` 加当日工作区改动。下表为 2026-12-16 的变更结果。后续各节保留改造前的证据及目标，部署验证见[重构台账](refactoring-plan.md)。

| 项目 | 工作台及生效方式 | 保留的边界 |
|---|---|---|
| C1 审批 | 审批方式切换保留空固件，实机要求由节点显式指定 | 不清空已有修订及部署保护 |
| C2 额度 | 系统设置管理构建时限、BuildKit 内存、CPU 和进程数。任务领取时保存预算和 Git 策略。本机与 HTTP 领取共用额度检查，构建环境与步骤可保存时限、CPU、内存、进程数、临时盘和单文件限制 | 不得突破节点上限。快照驱动和网络由部署端管理 |
| C3 来源 | 系统设置可登记 HTTPS 镜像、测试、管理对应令牌、配置锁文件来源映射与四类时限 | 管理员可按名称选择授权代理。白名单、出口地址和主密钥由部署管理。页面登记的公共镜像需直连。映射保持路径，目标主机独立认证 |
| C4 缓存 | 内容查找和展示列表分离，已覆盖唯一命中排在第 101 份的测试 | 使用前仍检查摘要、权限和文件 |
| C5 目标 | 可改静态校验和供源预览固件，已有明确节点保持原值 | 当前基线为 DS920+、DSM 7、Linux amd64 构建镜像。声明套件架构不能增加硬件能力 |
| C6 部署 | 补齐 Compose 环境映射、systemd 时限与交付清单、Mac 升级预检。管理员可配置署名、额外保护、保留期、告警、排队、重试、构建环境。策略变更有版本、操作者、时间及回退 | 数据库、端口、安装路径、主密钥、受信出口和节点注册由部署管理。定时检查、时区、连接超时、投递上限与退避、HTTP 目标停用、AI 计费及每日预算支持页面管理 |

### 运行中如何核对

1. 在「系统设置」预览并保存策略，重新打开确认修订号和继承状态。平台在提交完成后替换定时任务，页面读取同一调度器的下次触发时间。设置为 `-` 表示停用该项全局定时任务。项目自己的周期检查继续按对应入口配置执行。
2. 调整构建环境后，在步骤中重新选择环境并保存配方修订。查看「运行监控」的 Worker 预检与任务尝试，对比实际领取预算。检查队列和租约时使用各自的截止时间。
3. 令牌框留空沿用原值，替换时输入新值，撤销时明确选择清空。停用目标和撤销凭据独立于历史修订。测试镜像时检查目标主机，下载按锁文件摘要验证。测试用本地 HTTPS 端点验证了路径编码、目标独立鉴权和内容校验。
4. 在「连接、通知与重试」调整 SMTP、Webhook、HTTP、MCP、目录和下载超时。通知投递次数在入队时固定。检查历史通知时，分别查看原流程的结论和投递记录。告警状态变更才记录事件，恢复后允许再次触发。

以下各节保留 2026-12-15 的排查基线，供核对迁移原因。实际配置以本页上表和[运行手册](../../platform/administration.md#系统设置)为准。

## 优先解决的配置冲突

| 编号 | 改造前的行为和影响 | 目标与验收 |
|---|---|---|
| C1 · V1.1 | [切换审批方式](../../../web/src/components/WorkflowApprovalFields.vue)时，自动和 AI 模式在固件为空时填入 `7.4-90080`，缺证据默认拒绝。即使之前手动清空，切换模式也会重新填入。[后端](../../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowApproval.java)遇到非空固件就查实机证据 | 分开显示「静态兼容目标」与「要求实机通过」。新流程显式选择实机要求，保存和切换模式保留选择。已有审批修订不变。覆盖无实机、失败记录、缺失拒绝、缺失等待及部署保护 |
| C2 · V1.4 | [Java 本机执行器](../../../server/src/main/java/com/morningtider/spk/build/scheduling/PythonBuildExecutor.java)启动子进程时过滤掉 `SPK_BUILD_TIMEOUT_SECONDS`、`SPK_BUILDKIT_CLIENT_MEMORY_GIB`、`SPK_BUILDKIT_SNAPSHOTTER`。构建输入也没有这三项。Java 最多等 19 分钟。HTTP Worker 的 [systemd 示例](../../../deploy/systemd/sspks-build-worker.service)也写了 19 分钟 | 见[执行预算](#执行预算)。对两种模式分别输入 1800 秒、2 GiB 客户端内存和受支持的非默认快照驱动，检查实际进程参数及外层时限。只传需要的字段 |
| C3 · V1.4 | [依赖下载](../../../server/src/main/java/com/morningtider/spk/build/component/BuildDependencyMirrorClient.java)的匿名公共来源与超时写在 Java 中。扩展来源、令牌、代理在启动时加载。添加一个允许访问的地址不会更换锁文件中的原始下载地址 | 见[依赖源页面](#依赖源页面)。配置镜像后用模拟上游验证实际请求目的地、凭证归属和摘要。修改后新任务生效，旧任务可追溯 |
| C4 · V1.4 | [锁文件打包](../../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildLockedDependencyServiceImpl.java)通过 `archives.list()` 取得候选。[归档服务](../../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildDependencyArchiveServiceImpl.java)只返回最近 100 份，`findMatching` 也只查这 100 份。匿名公共来源的自动复用可能漏掉旧文件。按摘要直接读取另走一条路径 | 分离展示分页与内容检索。用 101 份不同时间的归档，唯一命中项最旧，断开上游仍能复用。损坏或无访问权时禁止复用 |
| C5 · V3.2 | 目标架构选择、镜像执行平台和 DSM 供源对象分散在三处。选中 `armv8` 不能证明可执行 ARM 镜像或可向 ARM 设备供源 | 见[构建平台和供源目标](#构建平台和供源目标)。保持首期 DS920+ 范围，运行前说明缺少哪项能力 |
| C6 · V4.2 | [Compose](../../../compose.yaml) 只向容器显式传递部分后端参数。例如依赖镜像、HTTP 连接、发布保护清单没有同名映射。只在项目 `.env` 增加这几项，按现有模板启动不会自动传入 | 逐个核对支持的部署模式及必需参数，生成脱敏的有效配置报告。以无敏感值的测试配置验证 Compose、systemd 和实际 MacBook 启动方式。关键保护项缺失要阻止切换 |

## 依赖源页面

改造前，[系统设置](../../../web/src/components/PlatformSettingsPanel.vue)能维护 [Git 拉取参数](../../../web/src/components/ResourceFetchSettingsPanel.vue)、准备构建镜像、上传归档及从已允许的镜像导入。[依赖归档面板](../../../web/src/components/BuildDependencyArchivesPanel.vue)显示来源、认证状态和代理启用状态。缺少管理这些连接的入口。

1. 在「系统设置 → 依赖源」维护名称、用途、启用状态、上游来源、可选镜像、代理连接、认证引用和下载时限。支持测试、查看引用、停用和恢复上一修订。在「环境依赖」节点选择已授权的来源，默认继承平台设置。运行详情显示生效来源和策略版本。
2. 保留旧版默认行为。锁文件可直接读取 `registry.npmjs.org` 和 `files.pythonhosted.org` 的 HTTPS 文件。普通归档及单文件仍限明确允许的镜像。按来源分别控制「允许读取原地址」和「把某个上游映射到镜像」。首期支持路径保持一致的映射，路径规则不同的仓库需要对应适配器。禁止自行回退到未经允许的公网地址。
3. 新表单拆开连接、读取、单文件、整批时限。现值为 5 秒、5 秒、90 秒、8 分钟。整批预算由 `BuildLockedDependencyServiceImpl.bundle` 控制。单文件剩余时间不能超过整批剩余时间。分别报告连接失败、认证失败、读取超时、批次到期、空间不足和摘要不符。
4. 认证绑定规范化后的实际目标协议、主机和端口。改目标需重新绑定凭证，禁止转发原站令牌或跟随重定向。私有依赖不得进入跨权限的公共缓存。保留锁文件原摘要与下载后校验，不能为通过镜像测试改写摘要。缓存索引记录解析器、锁文件摘要、平台、ABI、源码回退选项和访问范围，命中后仍校验归档内容。
5. 用两个隔离的 HTTPS 服务测试直连、镜像、停用、重复来源、错误令牌、跨域跳转、错误摘要和同源默认端口。验证普通归档不能借用公共锁文件权限。分别对 npm 和 uv 做一次换源前后的结果比对。

## 执行预算

| 位置 | 当前实现 |
|---|---|
| [任务分配](../../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java)与[续租](../../../server/src/main/resources/mapper/build/BuildTaskMapper.xml) | 构建默认 900 秒，允许 60 至 3600 秒。硬截止为领取时间加构建时限再加 300 秒。心跳租约 90 秒，每次续租取滚动期限与硬截止的较早者 |
| [Python Worker](../../../worker/build-worker.py) | 自行读取构建时限，默认 900 秒。常规构建从取源前计时，加 180 秒，取源后按剩余时间和构建时限取小值。应用归档组包分支另给准备归档 900 秒。HTTP 心跳间隔 10 秒，本机由 Java 续租 |
| [Shell](../../../worker/build-spk.sh) | 步骤读取 `SPK_WORKER_BUILD_SECONDS`，上限 3600 秒。普通容器 1 CPU、1 GiB、128 个进程、单文件 512 MiB、临时目录 256 MiB。BuildKit 后端 2 CPU、512 个进程、默认 2 GiB，客户端默认 1 GiB |
| 镜像准备 | `BuildImageServiceImpl.claim` 租约 6 分钟，本机 Java 等待 5 分钟，Python 拉取或导入时限 240 秒。单独计算，避免被构建超时掩盖 |

以构建配置 1800 秒为例，平台硬截止为 2100 秒，本机模式下 Python 可能仍按 900 秒算，外层等待 1140 秒。仅提高 Docker 虚拟机内存也不会提高每个容器的内存上限。

**迁移要求**　平台按任务固定取源、准备依赖、执行、归档和交付预算。HTTP 领取和 Java 本机输入共用同一结构。调度前检查外层进程时限、节点上限和预留时间，无法满足时说明冲突，禁止静默缩短。Worker 以单调时钟扣减剩余预算，阶段超时与租约失效分开记录。使用模拟时钟验证 19 分钟边界、耗时取源、独立组包、撤销及回传。旧 Worker 只领兼容任务。

**资源设置**　构建环境预设提供 CPU、内存、进程数、工作区与单文件额度。区分普通容器、BuildKit 客户端和后端。Worker 报告上限、可用空间、支持的快照驱动和网络能力。配置只能在授权范围内选择，不能借页面挂载宿主目录或改变容器权限。

## 构建平台和供源目标

- **依赖目标与套件声明**　[资源字段](../../../web/src/utils/workflowResources.ts)和[画布](../../../web/src/pages/AdminWorkflowPage.vue)都给 uv 预填 `linux-x86_64`、`cp314`、`wheels`，可编辑。锁文件解析支持 Linux x86_64、aarch64。工作流目标枚举含 `geminilake`、`x86_64`、`armv8`。这些字段分别描述依赖、ABI 和套件适用范围。
- **执行平台**　镜像拉取、离线导入、容器创建、[镜像证据校验](../../../server/src/main/java/com/morningtider/spk/build/support/BuildAttemptLogCodec.java)和任务完成校验均限定 `linux/amd64`。交叉编译需有明确工具链和产物架构验证。只有执行端实际支持且回传校验同步支持，才可开放新镜像平台。
- **供源和验收**　[首期决策](../decisions-and-open-items.md)指定 DS920+。目前 [DSM 目录](../../../server/src/main/java/com/morningtider/spk/repository/controller/DsmRepositoryController.java)按机型、`geminilake` 和 DSM 7 过滤，请求中的次版本及构建号参与匹配。管理端查询当前供源版本、回退、[构建候选检查](../../../server/src/main/java/com/morningtider/spk/build/support/BuildPackageInfo.java)及验收源选择仍引用 `7.4-90080`。`SPK_TARGET_DSM` 影响健康信息和制品列表的实机结果查询，无法统一切换上述逻辑。
- **同步位置**　保留首期目标为默认档案，区分最低 DSM、兼容性校验版本和可选实机要求。统一读取目标的地方还包括第三方目录默认值及自动发布、AI 配方提示、网页目录、回退弹窗和 [DSM 验证脚本](../../../deploy/tools/verify-dsm-source.py)。新增目标前回归现有目录、旧链接、错误机型空结果、原版本回退及不同架构互不覆盖。

## 后端部署参数清单

[application.yaml](../../../server/src/main/resources/application.yaml) 显式引用 19 个环境变量，[Java 主代码](../../../server/src/main/java/com/morningtider/spk)另有 32 个。按 `${大写名称…}` 提取并去重，共 51 个，其中 15 个在仓库 Compose 模板的 `platform.environment` 有同名键。这个数不含 Spring 隐式绑定、Worker 独有参数或内部任务字段。部分参数仅用于特定部署方式，不能用差集数量推断缺陷数量。

| 用途 | 现有参数 | 现状与建议归属 |
|---|---|---|
| 发布信息 | `SPK_PUBLIC_BASE_URL`、`SPK_PUBLISHER_NAME` | 地址当前只读，发布者参与新配方署名。页面维护发布者默认值，保留项目署名。修改供源地址前核对部署允许域名、证书、反代、下载和历史链接 |
| 发布保护与目标 | `SPK_PRIVATE_PACKAGE_IDS`、`SPK_TARGET_DSM` | 部署强制项只读。管理页可追加保护，列明拒绝来源。目标固件与机型统一引用目标档案 |
| 保留策略 | `SPK_ARCHIVE_RECOVERY_DAYS`、`SPK_BUILD_LOG_RETENTION_DAYS` | 均默认 30 天。前者是已归档制品恢复期限，后者控制日志清理。草稿预览输入另有用途。分开编辑，缩短前预览影响 |
| Git | `SPK_GIT_ALLOWED_ORIGINS`、`SPK_GIT_CA_FILE`、`SPK_GIT_HTTPS_PROXY` | 允许的源、证书文件和网络边界由部署控制。管理员管理授权范围内的连接、代理选择和测试。已有拉取参数继续复用 |
| 依赖下载 | `SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS`、`SPK_BUILD_DEPENDENCY_MIRROR_TOKENS`、`SPK_BUILD_DEPENDENCY_HTTPS_PROXY` | 启动时解析。迁入[依赖源页面](#依赖源页面)，旧部署凭证仅显示绑定状态 |
| 镜像 | `SPK_BUILD_IMAGE_REGISTRIES`、`SPK_BUILD_IMAGE_ARCHIVES`、`SPK_BUILD_IMAGE_ARCHIVE_BYTES` | 已有镜像准备和上传。补仓库启停、凭据来源和有效上限。归档目录、Docker 登录及硬上限留在执行环境 |
| 依赖与应用归档 | `SPK_BUILD_DEPENDENCY_ARCHIVES`、`SPK_BUILD_DEPENDENCY_UPLOAD_BYTES` | 目录未配置时存储不可用。显示实际可用性和 512 MiB 默认限额，软限额不得超过部署上限 |
| 任务时间 | `SPK_BUILD_TIMEOUT_SECONDS` | 见 C2。运行页分开列出排队、取源、构建、交付和剩余时间 |
| 调度 | `SPK_UPSTREAM_CHECK_CRON`、`SPK_UPSTREAM_CHECK_ZONE`、`SPK_EXTERNAL_SOURCE_SYNC_CRON` | 平台周期检查和第三方发现默认关闭，项目间隔、工作区和日历调度另有入口。展示实际触发器、时区、上次和下次。运行中修改需重新注册相应定时任务并取消旧触发器 |
| 流水线 HTTP | `SPK_WORKFLOW_HTTP_TARGETS` | [节点只能选名称](../../../web/src/components/WorkflowHttpFields.vue)。连接、认证和路径权限由 `UpstreamWorkflowHttp` 启动加载。补管理员连接管理、测试和引用检查 |
| 第三方套件源 | `SPK_EXTERNAL_CATALOG_HOSTS`、`SPK_EXTERNAL_PACKAGE_HOSTS`、`SPK_EXTERNAL_HTTPS_PROXY` | 已有源管理。区分目录和安装包下载授权，展示各自的代理、限制与连通性 |
| 平台事件 | `SPK_WEBHOOK_ALLOWED_HOSTS`、`SPK_WEBHOOK_URL`、`SPK_WEBHOOK_TOKEN`、`SPK_WEBHOOK_CATEGORIES`、`SPK_WEBHOOK_POLL_MS` | 兼容部署通道和数据库通道，展示重复目的地、订阅范围和重试策略。与流水线通知分开管理 |
| AI 计费 | `SPK_AI_RECIPE_RATES`、`SPK_AI_RECIPE_DAILY_BUDGETS` | 模型和调用参数已有页面。费率与项目金额预算由 `AiRecipePricing` 启动加载，补计价单位、币种、UTC 结算日和变更历史 |
| 部署基础 | `PORT`、`DATABASE_URL`、`SPK_DB_POOL_SIZE`、`SPK_STORAGE`、`SPK_MAX_UPLOAD_FILE_SIZE`、`SPK_MAX_UPLOAD_REQUEST_SIZE` | 启动和文件系统参数。管理页仅展示脱敏状态和上限，无编辑任意路径、数据库地址的入口 |
| 本机执行 | `SPK_LOCAL_BUILD_ENABLED`、`SPK_LOCAL_BUILD_TOOLS`、`SPK_LOCAL_BUILD_STATE`、`SPK_LOCAL_BUILD_PYTHON` | 影响启动时组件选择及运行权限。显示当前是 Java 本机调度还是独立 HTTP Worker，提供预检 |
| 引导与注册 | `ADMIN_USER`、`ADMIN_PASSWORD`、`SPK_ADMIN_SETUP_TOKEN`、`SPK_WORKER_PASSWORD`、`SPK_WORKER_REGISTRATIONS` | [管理员初始化](../../../server/src/main/java/com/morningtider/spk/auth/service/DatabaseAdminDetailsService.java)仅在空库执行，已有账号从数据库认证。Worker 当前在启动时注册。页面只显示节点身份、状态与轮换指引 |
| 主密钥 | `SPK_AI_MASTER_KEY`、`SPK_GIT_CREDENTIAL_MASTER_KEY`、`SPK_EXTERNAL_SOURCE_MASTER_KEY`、`SPK_WEBHOOK_MASTER_KEY`、`SPK_DEPENDENCY_MASTER_KEY` | 部署侧提供。只报告能否解密和是否缺失，禁止返回密钥。迁移数据库时单独核对密钥匹配 |

## Worker 的配置边界

对照 [Python 入口](../../../worker/build-worker.py)、[宿主脚本](../../../worker/build-spk.sh)和[容器脚本](../../../worker/build-application.sh)，以下 14 个部署参数独立于上面的后端清单。通过工作台选择构建环境后，页面应在提交前校验执行节点是否具备对应能力。

| 用途 | Worker 独有参数 | 生效范围和页面处理 |
|---|---|---|
| 节点接入 | `SPK_WORKER_NAME`、`SPK_WORKER_API_URL`、`SPK_WORKER_API_PORT` | HTTP 模式默认用 `spk-worker` 连接本机 8090。远程地址需 HTTPS 和注册名称。页面展示身份、最后报告时间和连接状态，凭据文件留在节点 |
| 缓存位置 | `SPK_WORKER_MIRROR_DIRECTORY`、`SPK_WORKER_DEPENDENCY_ROOT` | Git 本地镜像和旧版依赖缓存由部署挂载。展示是否可用、命中来源及固定摘要，禁止流水线填宿主机路径 |
| 领取前检查 | `SPK_WORKER_MIN_FREE_BYTES`、`SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES` | 默认保留磁盘 2 GiB，内存门槛默认关闭。显示检测值和未领取原因。容器内存上限另行设置 |
| BuildKit 运行环境 | `SPK_BUILDKIT_IMAGE`、`SPK_BUILDKIT_CONFIG`、`SPK_BUILDKIT_NETWORK`、`SPK_BUILDKIT_PROXY` | 由节点注册固定镜像、只读配置和受控出口。构建环境选择已验证的组合。普通构建保持断网 |
| BuildKit 资源 | `SPK_BUILDKIT_MEMORY_GIB`、`SPK_BUILDKIT_CLIENT_MEMORY_GIB`、`SPK_BUILDKIT_SNAPSHOTTER` | 后端 1 至 64 GiB，客户端 1 至 16 GiB。快照驱动为 native、overlayfs 或 auto。预检资源总量与驱动支持，区分声明值和实测值 |

与平台同名的五项是 Git 代理、Git CA、构建时限、镜像归档目录和依赖归档目录。两个进程中的同名变量可能取值不同。远程节点应验证能读取同一摘要的文件，仅比较路径字符串无法证明内容可用。

其余参数用于进程交接。例如 `SPK_WORKER_BUILD_SECONDS` 由剩余预算计算，`SPK_WORKER_CONTAINER_SCOPE` 标记清理范围，`SPK_WORKER_VERIFIED_TREE` 记录校验结果，`SPK_INPUTS` 和 `SPK_OUTPUTS` 提供步骤输入输出。保留这些协议字段，页面通过步骤、绑定和资源配置生成它们。

## 改造前的其他固定值和已有入口

| 范围 | 代码与当前行为 | 处理方式 |
|---|---|---|
| 自动化 | [AutomationSettings](../../../server/src/main/java/com/morningtider/spk/platform/dto/AutomationSettings.java) 有本地接口和 SQLite 草稿。排队默认 180 分钟、调度补试 2 次间隔 5 分钟、资源传输共 3 次间隔 30 秒。前端未接入这组接口，环境预设尚未应用到编辑器 | V1.2、V3.2、V4.1 共用表单和版本控制。区分排队超时、资源传输和执行失败。`WorkflowRecovery` 对无法分类的取源失败仍跳过补试 |
| 上游查询与下载 | `HttpsGitVersionLookup` 固定 `/usr/bin/git`，查引用等 12 秒。`GithubUpstreamVersionService` 的 API 连接与读取为 5 秒、10 秒。`GithubAssetDownloader` 附件下载共享 10 分钟时限，支持 6 段并行，单端点或分段内部最多尝试 3 次，还可能切换端点。Worker 的 Git 设置仅在取源路径使用，代理、凭证或必须 Git 检出的路径有不同重试和归档限制 | V3.1 将通用 HTTPS Git、GitHub Release、源码归档和附件标成不同能力。展示各自网络策略和重试预算，不能对所有通道套用一个 Git 参数。保留各提供方的受信端点和认证范围 |
| 构建模板 | [容器脚本](../../../worker/build-application.sh)固定 Maven 离线 package、npm ci、pnpm 冻结锁文件、Python 离线 wheel。npm 和 pnpm 脚本名可选。锁文件解析支持 npm v2/v3 和 uv v1 | V3.2、V5.1 将目标、脚本和产物路径归入配方。新增解析器要有能力声明和样例。发现 Dockerfile 或 requirements.txt 只能给出候选方案 |
| 流程上限 | `UpstreamWorkflowGraph` 限 24 节点，`BuildPipelineDto` 与 Worker 限 12 步，循环最多 256 项、并行参数上限 16。画布、后端、日志阶段格式重复约束 | V2.1 统一返回当前可用范围。协议上限随版本验证，页面只接受范围内的配置。循环并行参数不等于 Worker 并发槽位 |
| 存储与上传 | Spring 默认文件与请求均 1 GB，[Nginx 示例](../../../deploy/nginx/nginx-platform-https.conf)为 1024m，镜像默认 1 GiB。依赖归档解压上限 4 GiB、25 万条。Worker 的 GitHub 回退归档另限 256 MiB、展开 2 GiB | V4.2 逐路径列出网关、请求体、文件和展开限制，预留 multipart 开销。外部网关未探测时标为未知。保留归档校验与空间预留 |
| 日志与监控 | Worker 和 `BuildAttemptLogCodec` 均限定预览 256 KiB、归档 8 MiB。页面也写了 8 MiB。预检只存最后一次报告，90 秒后标旧。`dateTime.ts` 固定上海时区，日历触发器可另选时区 | V1.3、V4.2 返回每次尝试的实际截断位置、上限和过期状态。分节点显示预检与心跳。区分显示时区、触发时区和 UTC 存储 |
| 通知 | `WorkflowNotificationServiceImpl` 固定 SMTP 465/587，连接 3 秒、读写 5 秒。投递默认次数 3 写在 [Mapper](../../../server/src/main/resources/mapper/upstream/WorkflowNotificationDeliveryMapper.xml)，退避 30、120 秒写在 Java。平台事件 Webhook 又有独立的失败重试 | V4.2 连接页配置授权范围内的超时、次数和退避。区分通知失败与原流程结论，保留加密传输约束 |
| 其他客户端 | `ExternalCatalogClient` 目录 15 秒、安装包 10 分钟，`UpstreamWorkflowHttp` 15 秒，`AiMcpClient` 连接 4 秒、请求 8 秒。模型请求时限已有页面 | V4.2 连接级配置与诊断。保留协议版本、请求体上限和工具权限校验 |
| 部署与升级 | [升级脚本](../../../deploy/systemd/upgrade-systemd.sh)和反向代理示例指向本机 8090，[镜像构建文件](../../../deploy/compose/Dockerfile)直接复制带版本号的 JAR。Compose 的宿主映射端口和 Java 监听端口分开 | V4.2 由同一部署参数生成服务、代理和健康检查，稳定构建产物文件名。验证非默认端口和版本升级 |

在后端主代码、Worker 执行脚本和部署模板中按 BookOrbit、MoviePilot、qBittorrent、postgresql18 搜索，未发现按这些项目名分派构建的逻辑。前端存在示例占位文字。项目是否能自动构建仍受提供方、执行器、依赖、目标平台和审批条件约束。

## 变更与验收规则

1. 沿用现有系统设置、连接管理、流水线和 SQLite。服务端按用途返回类型明确的字段、默认值、当前值、来源、允许范围、生效时间和受影响对象。项目或节点显式配置优先于环境预设和平台默认值，但不能放宽部署限制。协议常量、摘要校验、路径边界和权限判断由代码维护。
2. 旧实例第一次升级保持已有部署值和任务行为。可迁移项在管理员保存后使用数据库修订，未迁移项仍按原部署配置读取。区别继承、明确禁用和清空。保存时检查配置版本，避免两个管理员互相覆盖。支持预览影响、回退和脱敏审计。
3. 任务固定非敏感配置及凭据引用，记录修订和实际取值。后续更改默认值只影响新任务。凭据撤销、禁用来源和发布保护立即复核，禁止用历史快照恢复已撤销权限。令牌只写、加密保存，保留、替换和清除分开操作。普通操作员不能修改系统级出口。
4. 每项验收至少核对页面保存、重新打开、后端读取、实际使用、重启后保留、旧任务行为和越权拒绝。定时策略另测修改后只触发一次。没有运行证据时保留待做状态。

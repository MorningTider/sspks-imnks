# Worker 与构建环境

[文档导航](../README.md) · [部署与运维](README.md) · [平台部署](operations.md) · [流水线配置](../projects/configuration.md) · [排障](troubleshooting.md)

Worker 是一次领取一个任务的执行进程。平台保存队列、配方和运行记录，Worker 在执行机上准备源码、镜像和依赖，启动隔离容器，再把日志、产物或失败原因交回平台。宿主机提供计算资源，同一台主机可以运行多个 Worker。一个 Worker 也可能为同一任务先后启动多个容器。

需要按负载创建、销毁进程时，使用[受管实例池](resources.md#接入受管实例池)。部署时注册主机管理进程。平台计算目标实例数，管理进程执行创建和回收。常驻数设为零时，管理进程仍维持通信。只启动 [Compose 服务](../../compose.yaml)不会启动独立 Worker。

```mermaid
flowchart LR
    A[平台队列与实例策略] --> B[主机管理进程同步目标]
    B -->|缺少实例| C[创建目录并启动 Worker]
    C --> D[预检与领取任务]
    D -->|取得租约| E[准备输入与隔离执行]
    E --> F[续租和回传结果]
    F -->|仍需保留| D
    B -->|需要缩容| G[停止接单并等待任务完成]
    G --> H[进程退出和实例回收]
```

制作首个安装包前，先确认执行机预检通过，能[按目标架构领取任务](worker-architecture.md)。默认目标为 `linux/amd64`。ARM64 构建节点需显式设置 `SPK_WORKER_TARGET_PLATFORM=linux/arm64`。

## 选择执行方式

| 方式 | 适用场景 | 启动入口 |
| --- | --- | --- |
| 受管实例池 | 同机或远程多实例、按队列和资源扩缩容 | [先登记主机管理器](resources.md#接入受管实例池)，再在工作台配置常驻数、最大数和并发额度 |
| 同机 HTTP Worker | 平台和构建账号分开运行 | [systemd 服务](../../deploy/systemd/sspks-build-worker.service)与[定时器](../../deploy/systemd/sspks-build-worker.timer) |
| 远程 HTTP Worker | 另一台机器提供资源，或多台构建机共用队列 | 每个节点独立注册，经 HTTPS 访问 Worker 接口 |
| Java 本机构建 | 由平台进程调度本地工具 | 默认关闭，见[本机配置](#java-本机构建) |

## 同机 HTTP Worker

1. 在专用 Linux 构建账号下准备无根 Docker、Git、Bash 和 Python。建议使用 Python 3.12 或 3.13 并安装 Pillow 和 packaging。先验证 `python3 -c 'import tarfile, PIL.Image; assert hasattr(tarfile, "data_filter")'` 和 `docker info`。
2. 为平台设置 `SPK_WORKER_PASSWORD`，值为独立生成的 64 位小写十六进制字符串。空值禁用本机账号 `spk-worker`。在执行端将同一凭证存入 `/etc/sspks-worker-password`，由 root 持有，权限 `0600`。systemd 通过 `LoadCredential` 提供给执行端。凭证与管理员账号分开使用。
3. 按同批发行包中的 [runtime.list](../../worker/runtime.list) 将入口和完整的 `sspks/` 目录安装到 `/opt/sspks-platform/`，保留相对路径与执行权限。将运行清单和相同版本的 `platform.jar` 放在入口旁。在安装目录运行 `python3 -B sspks_upgrade_contract.py --check-runtime` 核对验收配置与架构映射。外置规则参见 [Worker 开发与发行](../../worker/README.md)。安装上表的服务与定时器，创建 `sspks-worker` 专用账号。
4. 在 `/etc/sspks-worker.env` 设置 `DOCKER_HOST=unix:///run/user/<实际 UID>/docker.sock` 和 `XDG_RUNTIME_DIR=/run/user/<实际 UID>`。本机 API 端口默认 8090，可用 `SPK_WORKER_API_PORT` 修改。按需配置[镜像](#构建镜像缓存)和[依赖目录](#构建依赖缓存)。
5. 重启已更新配置的平台，执行 `sudo systemctl daemon-reload` 和 `sudo systemctl enable --now sspks-build-worker.timer`。在「运行监控」检查在线时间、可用内存、预检和支持的能力。

定时器在开机后 30 秒首次触发，之后在上次执行退出 15 秒后再次触发。每次最多领取一个任务。这个周期决定多快发现排队任务，项目检查新版的频率在[流水线触发节点](../projects/configuration.md#定时触发)配置。

[自动验证流水线](../projects/automatic-verification.md)需要执行端明确配置可信工具目录。仅使用原有功能时保持原环境即可。

### 领取能力

[执行端](../../worker/sspks/runtime/worker.py)在领取前检查运行环境。基础检查失败时声明的配方能力为 0。具备托管模板基础条件、缺少 Pillow 时为 5。安装 Pillow 后普通步骤上报 19，支持公共目录工具链和脚本环境锁。显式配置隔离 BuildKit 并通过预检后上报 20，支持 BuildKit 客户端锁。普通 Worker 即使版本号更高，也不能领取需要 BuildKit 的任务。详见[自动工具链与依赖准备](../development/automatic-build.md)。

## 注册远程 Worker

在平台服务配置 `SPK_WORKER_REGISTRATIONS`，格式为逗号分隔的 `节点名=凭证`。节点名以小写字母开头，最多 32 个字符，支持小写字母、数字及连字符。每个节点使用独立的 64 位小写十六进制随机凭证。`spk-worker` 保留给既有本机账号。添加、轮换或移除节点配置后，重启平台服务使配置生效。

在节点服务配置 `SPK_WORKER_NAME` 和 `SPK_WORKER_API_URL`，并通过既有 `worker-password` 文件交付该节点的凭证。API 地址填写证书可信的专用 HTTPS 站点根地址，例如 `https://workers.example.com`。通过受信网络访问该站点，由它将 `/api/worker/builds/` 转发给平台。公开套件源继续使用部署中原有的路由配置。

注册的节点从同一队列按执行能力领取任务。构建和镜像任务的租约绑定领取节点，续期、Git 凭证领取及结果回传均核对该绑定。停用一个节点后，已领取任务按租约期限回收。远程执行节点应能读取相应的已核验依赖归档，以及任务需要的离线镜像归档。

远程部署应使用独立的服务定义。仓库内的 systemd 示例依赖同机的 `sspks-platform.service`，远程节点应按实际服务关系调整。`CREDENTIALS_DIRECTORY` 中的 `worker-password` 要与节点名配对。

## 租约、超时与取消

支持心跳的任务在领取时取得 90 秒滚动租约。硬截止时间为构建时限加 300 秒，无心跳的兼容模式直接使用硬截止时间。取消排队任务会立即生效。正在执行的任务要等执行端确认或租约到期，取消期间继续占用构建槽位。

Worker 在领任务之前会清理上次异常退出遗留的构建容器和临时目录。清理按同一安装目录、运行账号和状态目录确定范围。同一范围只允许一个 Worker 进程持有工作锁。被中断的任务仍按平台租约超时，管理员可在任务历史中重试。 清理后，Worker 会检查工作目录所在文件系统的可用空间，默认至少 2 GiB，可用 `SPK_WORKER_MIN_FREE_BYTES` 调整。低于阈值时任务继续排队。「构建任务记录」与「构建资源 → 镜像缓存」显示当前执行方式的最近一次预检、工作区可用空间和阈值。预检失败会显示原因，恢复后原排队任务继续领取。HTTP Worker 每次可以尝试领取任务前报告预检。Java 调度在队列有任务时报告。报告超过 90 秒会显示为上次预检，长时间构建时也可能出现。平台重启后由执行端重新回报。

在 Linux 的 HTTP Worker 环境（例如 `/etc/sspks-worker.env`）或 Java 本地构建的平台环境中，可设置 `SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES`。例如 `536870912` 表示领取构建前至少留有 512 MiB 宿主可用内存，默认 `0` 表示关闭这项检查。工作台显示宿主机 `MemAvailable` 和配置阈值。低于阈值或无法读取时，任务继续排队，资源恢复后的预检通过时可领取原任务。

使用独立 HTTP Worker 时，长时间源码构建需要在平台服务与 Worker 环境中同时设置 `SPK_BUILD_TIMEOUT_SECONDS`。默认 `900` 秒，允许 `60` 至 `3600` 秒。平台的构建租约预留额外 300 秒处理拉取、归档和上报。若使用 systemd HTTP Worker，同时将 `TimeoutStartSec` 调整为至少构建时限加 300 秒。

**执行预算**　Java 本机模式也传递构建时限、BuildKit 客户端内存与快照驱动，外层超时按任务预算加 300 秒计算。独立 Worker 需同时满足平台注册能力和本机资源限制。仓库的 systemd 示例保留 66 分钟，升级旧服务时核对已安装单元。已领取的尝试保留当时的额度与 Git 策略。

## 领取时检查网络与缓存

在「网络与下载 → 服务连接与代理 → 网络出口」调整选择。平台下发本次租约用到的标识，Worker 从自己的 `SPK_APPROVED_PROXIES` 和 `SPK_TOOLCHAIN_MIRRORS` 查找已授权地址。同机与远程节点都需具备相应授权。平台撤销授权后不会继续下发旧标识。节点缺少配置时应修复授权或改选其他可用出口。测试连接只验证平台侧，实际拉取需在目标 Worker 复核。

| 需要的输入 | 位置与检查方法 |
| --- | --- |
| 工具版本和目标摘要 | 平台「构建资源 → 工具目录」查看核验时间、目标架构和约束。缓存命中只表明平台可以解析版本 |
| 镜像和镜像层 | 目标执行机的 Docker 引擎。核对引用摘要、镜像配置 ID 和平台。远程主机间不会自动复制镜像层 |
| 构建依赖 | 对应 Worker 的缓存目录、已校验归档或镜像中的预置文件。按模板、架构及锁文件检查实际内容 |

变更出口后使用新租约验证。普通构建容器断网，代理配置不传给用户脚本。隔离 BuildKit 使用[单独的受控出口](#隔离-buildkit-构建)。具体授权范围、同步机制和错误码见[构建网络与离线复用](network.md)。

## 拉取源码

[资源获取指南](resources.md)介绍策略继承、缓存、分批恢复、固定 HTTPS 和 Release 输入，以及同一台 Mac 启动多个 Worker。

选择沿用部署时，平台 HTTPS Git 版本检测和 Worker 源码拉取分别读取各自的 `SPK_GIT_HTTPS_PROXY`，例如 `http://proxy.example.org:3128`。代理地址不应携带凭据。工作台还可选择明确直连或已授权代理。Git 出口只影响 HTTPS Git 子进程，GitHub API 和发行附件单独配置。

构建节点与 GitHub 连接不稳定时，可以在 Worker 环境中配置 `SPK_WORKER_MIRROR_DIRECTORY`。管理员将可信仓库的 bare 镜像保存为 `<仓库 URL 的 SHA-256>.git`，并向 Worker 提供只读权限。镜像包含任务固定提交时优先从本地获取，否则继续使用 GitHub HTTPS。上游版本检测仍使用项目配置的 GitHub API。

Worker 默认先查本地缓存，再用普通和分批 Git 拉取固定提交，共用十分钟。管理员可在「网络与下载 → 源码与依赖获取」调整策略顺序、Git 总时限、低速等待、重试、归档回退和缓存。设置在 Worker 下次领取任务时生效。按默认设置，传输速度连续 90 秒低于每秒一字节时，Git 会中止该次请求。需要真实 Git 提交的 BuildKit 步骤保留 Git 拉取错误。接受源码树的步骤在 GitHub 传输失败时可尝试官方源码归档。Worker 调用 GitHub API 获取固定提交的树摘要，核对归档重建的 Git 树，校验通过后才进入构建。源码归档最多准备七分钟，后续阶段使用本次构建任务的剩余时间。认证仓库和配置了 Git 代理或自定义证书的仓库继续使用相应 Git 配置。

需要把慢速下载放在构建入队前，可以在工作台加入「准备固定源码」。将上游项目的仓库和提交接到该节点，再把「源码归档」输出接到构建节点的「已准备源码（可选）」端口。平台保存归档及提交对应的 Git 树，支持该端口的 Worker 领取任务后离线核对并使用这份源码。重试构建节点时可以沿用本次运行中已准备的归档。

## 构建镜像缓存

在「构建资源 → 镜像缓存」打开[管理仓库与代理](network.md#在工作台管理仓库与代理)，核对仓库名单、主站和备用顺序。未启用在线管理时，平台和 Worker 仍使用 `SPK_BUILD_IMAGE_REGISTRIES` 等启动配置。

管理员输入 `python:3.13`，选择 `linux/amd64` 并提交。平台按 `docker.io/library/python` 查询指定标签，选择目标架构的清单并核对配置摘要和架构。队列展示并保存固定摘要，同一架构、同一摘要的同一引用在排队或执行中时复用任务。「重新准备」使用原摘要，再次输入标签才查询它的最新指向。也可直接提交完整的 `仓库/路径@sha256:摘要`，适用于已有摘要或不允许匿名解析的仓库。离线导入仍单独处理。

Worker 优先核对本地引用和镜像站缓存，未命中再拉取并核对目标平台和镜像标识。Docker Hub 官方库按已选镜像站的顺序拉取，其他命名空间不会自动套用官方库规则。手动指定的镜像站只能切到也已授权预热的备用仓库。沿用 Docker 引擎时，网络、加速和私有仓库登录由引擎所在节点管理。

使用多架构索引时，流水线保留配置的仓库摘要，镜像缓存和构建结果记录目标平台所选镜像变体的配置 ID。各阶段日志同时包含配置引用、核验后的配置 ID 和平台。需要从本地索引解析变体的构建节点使用支持 `docker image inspect --platform` 的 Docker API 1.49 或更高版本。普通单平台镜像沿用兼容的本地检查。 [Docker 镜像检查说明](https://docs.docker.com/reference/cli/docker/image/inspect/)

后台显示排队、执行、结果和更新时间，下载、认证或平台校验失败可重新提交。执行端离线后需要等待租约到期。

管理员可在受信构建机用 `docker image inspect --format '{{.Id}}' 镜像引用` 获取完整镜像 ID，用 `docker image save --output image.tar 镜像引用` 导出一个未压缩的 Docker 归档。在「构建资源 → 镜像缓存 → 导入离线镜像」上传归档并填写完整 ID。执行端核对所选 Linux 目标架构、配置摘要和各镜像层的内容摘要，只将校验通过的单镜像导入本地 Docker。归档中携带的标签会被移除。之后在流水线填写同一个完整镜像 ID。经典 Docker 存储的镜像 ID 对应配置摘要。使用 containerd 镜像存储时也支持以单平台 OCI 清单摘要标识的导出包，额外核对清单、配置和各压缩层摘要，并重建无标签的索引。镜像 ID 可用于离线复现。

在平台服务和执行构建的 Worker 或 Java 本地调度中配置同一个 `SPK_BUILD_IMAGE_ARCHIVES` 绝对路径。systemd 部署可用 `/var/lib/sspks-platform/image-archives`，归档目录由平台服务账号所有，组为 Worker 账号的组，权限为 `2750`。平台将文件保存为 `0640`，Worker 只读。默认每包最大 1 GiB，可在[目录与上传设置](runtime-settings.md)调整，受 `SPK_BUILD_IMAGE_ARCHIVE_BYTES` 和反向代理请求上限约束。当前归档用于重复准备镜像，部署者可在镜像稳定入库后按磁盘空间清理留存文件。接口为 `POST /api/admin/build-images/offline`，上传原始 `application/x-tar` 内容，并用 `X-Build-Image-Id` 请求头提供完整 ID。

## 镜像恢复与项目环境适配

先在「构建资源 → 工具目录」展开「流水线版本锁定记录」。最近 50 条步骤锁按执行镜像分组，可按当前引用、历史修订、项目已删除和流水线已删除筛选。每个步骤只锁定它使用的工具。多个步骤可以共用同一镜像，记录数和运行中的容器数分别统计。删除项目或流程后，保留下来的锁可用于追溯。要核对某次构建，点击「查看任务」，对照配方、实际镜像 ID 和「环境预检与适配记录」。

### 执行镜像缺失时

先查「镜像检查」和「准备并核验工具链」日志。原始镜像丢失时，Worker 必须找回同一镜像，核对完整 ID 和目标架构。换用候选环境解决的是工具不兼容，不能绕过原始镜像校验。

1. **恢复本地 ID**。依次核验执行机资源目录 `image-backups` 下的备份、`SPK_BUILD_IMAGE_ARCHIVES` 中的离线归档。已有归档校验失败时停止这条恢复路径。两者均缺失时才查仓库来源。
2. **重新拉取已准备的镜像**。本机需保有成功准备时写入的 `.origin` 记录，仓库仍列在 `SPK_BUILD_IMAGE_REGISTRIES` 中，且 Worker 允许访问公共工具链。按仓库摘要引用的镜像须匹配已准备的摘要。仅下载超时或仓库暂不可用等临时错误在预算内重试。回放关闭联网恢复。若只有一串本地 ID，没有可信备份和来源，请在目标机重新准备镜像或导入可信归档。
3. **检查 BuildKit 后台**。受管池管理进程在后台检查 `SPK_BUILDKIT_IMAGE`，固定 HTTP Worker 在领取前检查。仍须满足[隔离 BuildKit 构建](#隔离-buildkit-构建)的镜像、权限和网络要求。

### 备份和复核

非回放任务使用固定本地镜像时，Worker 尝试在 `image-backups` 保存去标签的归档，核验配置和镜像层。受管实例按主机和池分区。`SPK_WORKER_IMAGE_BACKUP_MIB` 控制归档总预算，默认 4096 MiB，独立于池缓存预算。设为 `0` 可停止新增归档，已有文件不会被清除。容量、磁盘预留或时间不足时会跳过，备份失败不阻断已核验的本地镜像。镜像归档不能代替项目和数据库备份。

距上次成功校验满 24 小时，或文件信息变化、校验记录丢失时，归档需要复核。受管池约每分钟维护一次，固定 HTTP Worker 在领取前维护，每轮选择一份到期归档。使用镜像时也会检查。繁忙、超时或文件正在变更时顺延，不能据此断定每份备份都在当天完成复核。检查日志中的 `verified existing backup`、`backup verification deferred` 或 `backup rejected`。确认损坏后，只有同 ID、同架构的本地镜像仍可用且资源允许，才会重新导出、验证并原子替换。否则保留现场，需从可信来源补齐。

### 工具缺失或版本不符时

项目环境适配默认关闭。授权只能用于已有工具锁、命中当前镜像 ID 的 Shell 脚本和 BuildKit 客户端。勾选「适配 Dockerfile 构建阶段」后，Worker 可在临时副本中调整能明确识别的基础镜像，并保留源仓库和公共镜像。动态引用需人工核对。完整示例见[项目切换编译环境](project-adaptation.md)。

1. 管理员进入「构建资源 → 项目构建环境」，选择具体项目，展开「项目环境适配」。尚未建立工具锁时，先按[迁移与回退](../development/automatic-build.md#迁移与回退)建立并审批修订。
2. 勾选「允许此项目自动适配执行环境」，填入步骤当前的固定镜像 ID。点击「查看预热镜像」，核对架构后「加入候选」，也可以使用候选列表右上角的 ＋ 按顺序添加候选，点击对应的 − 移除。开启自动匹配可信目录并启用真实项目试构建后，可以留空手动候选。仅手动指定时填写 1 至 32 个不同的候选 ID，每框一个。使用 `sha256:` 加 64 位小写十六进制字符，排除当前镜像。各执行机都需能取得对应架构的候选。
3. **按需允许首次下载**。候选来源可填 `registry.example.com/team/runner@sha256:<清单摘要>`。替换为实际获准的仓库路径和 64 位摘要，不填网址或标签。候选 ID 另填该目标平台实际的 Docker 镜像 ID，两种摘要可能不同。从预热目录添加时，若记录带有获准仓库的摘要引用，页面会一并填入来源，保存前请核对。来源留空时没有新的下载授权，仍可使用本机已有镜像和上文的恢复路径。
4. **添加要求**。每项填一个工具或系统库及其版本范围，最多 32 项。所有命中相同原始镜像的适用步骤都要满足这些要求。项目从仓库读出的要求与这些条件同时生效。若新要求与已有编译器或解释器锁冲突，还需明确勾选允许升级。Bash、Git、Docker 和 Buildx 仍按原锁校验。
5. **按需允许组合**。若没有一个候选同时满足要求，可勾选允许组合专属工具环境。先核对[来源镜像的目录布局](../development/automatic-build.md#预检与项目环境授权)、架构、运行库、授权许可和目录内容。只使用可信且不含敏感文件的镜像。
6. 点击「保存授权」并确认。保存不会立即启动构建。并发冲突时先对照修改再重新读取。关闭适配并保存可停止新任务使用授权，已排队任务保留入队配置，回放不切换候选。

首次下载还要求服务端和执行机允许公共工具链，并在两端的 `SPK_BUILD_IMAGE_REGISTRIES` 中允许相应仓库主机。例如，部署配置可加入 `registry.example.com` 并设置 `SPK_TOOLCHAIN_PUBLIC_ENABLED=true`。沿用已有允许列表时用逗号追加，替换示例主机后再部署。若派发时平台已关闭公共工具链，或本次任何一个候选的仓库权限被撤销，服务端会移除整份候选来源表，保留已授权的本地 ID 和版本要求。Worker 下载时还会复核自己的允许列表以及拉取后的实际 ID。

**配置示例**。假设一个 Shell 步骤直接运行 `node build.js`，当前镜像提供 Node.js 22，新提交在 `package.json` 中要求 `>=24 <25`。把具备目标架构、Node.js 24 和原有平台工具的镜像加入候选。若清单未声明版本，可在「添加要求」填写 `node` 和 `>=24 <25`。使用 Python 3 时可以填写 `python` 和 `>=3.12,<3.14`，若原锁为 `python=3.11.9`，另勾选允许升级。系统库可填 `lib:openssl` 与 `>=3`，由 `pkg-config` 核对。额外命令可填 `tool:protoc` 与 `*`，仍需其 `--version` 输出可识别的数字版本。各项按项目实际需要选择。

在隔离流程创建新任务。原镜像满足要求时继续使用。否则 Worker 按顺序核验候选，优先选用能独立通过检查的环境，必要时按授权尝试组合。切换前在断网临时容器内运行合成样例。查看「环境预检与适配记录」和工具链日志，核对选择、升级或阻断原因。若没有批准的兼容版本，Worker 会在项目脚本启动前停止。启用真实项目试构建时，切换环境后使用审批过的步骤和本次源码在隔离目录构建，通过后沿用产物。仅符合条件的失败可用已重新验证的上次成功环境再试一次。设备验收和发布审批仍按原流程执行。

## 查看与回收 Docker 资源

进入「构建资源 → Docker 资源」。页面自动刷新只重新读取平台记录。受管池管理进程约每分钟采样一次。固定 Worker、旧版管理进程和未登记的外部容器不能提供同样的资源清单。

| 区域 | 如何判断 |
| --- | --- |
| Worker 采样 | 先核对主机、采样时间和完整性。超过两分钟未更新、采样不完整或采集失败时，项目用量标为缺测，回收暂停。缓存统计覆盖可识别的 Git、下载、依赖和构建层缓存。按每批 64 项查询容器和镜像，所有批次汇总为一次采样。超过传输预算会显示部分采样。 |
| 项目资源 | 分别看活跃任务、当前锁、运行和总容器数。点击「容器明细」可核对步骤容器或 BuildKit 后台的状态、完整容器 ID、任务 ID 和镜像 ID。残留表示任务已结束但最近采样仍能看到相应容器。等待下一轮检查，若仍存在，核对任务日志、实例状态和目录锁。展开执行镜像可比较配置引用与实测 ID。受管 BuildKit 后台镜像单独登记，实际用于构建时也会计入项目。镜像和备份占用只归到该主机记录过的项目。无有效用量时显示缺测。 |
| BuildKit 缓存 | 按项目汇总有记录的任务，每个任务取最后一次日志预览中标为 `CACHED` 和 `DONE` 的步骤数，分别显示命中和未命中。日志截断可能导致统计不全。没有可用记录时显示「暂无缓存日志」。缓存占用与淘汰量按池统计，不能直接分摊到单个项目。 |
| 镜像回收预览 | 逐项查看引用、保护原因、备份和回收状态。共享镜像可能在多个项目中重复出现，不同镜像也可能共享数据层。占用值不能直接相加或当作预计可释放量。 |

普通构建步骤通常运行一个临时容器，隔离 BuildKit 步骤另有一个独立后台。版本探测、试构建和并发任务也会启动短时容器。项目可复用镜像层和符合策略的缓存，每次任务使用独立工作区。结束时清理本次步骤容器。后台清理遇到活动容器、身份不符或目录锁被占用时保留现场。

只有管理员能在预览中点击「回收镜像」并确认单个目标。仅受管实例生成、有单一归属证明且至少 7 天未使用的试构建镜像可能符合条件。预热记录、BuildKit 后台镜像、仓库标签或摘要、备份、历史或当前引用、在途任务、多个主机报告相同镜像和不完整采样都可能阻止回收。删除流程不会自动删除镜像。预览和刷新不会触发回收。

同一主机每次有效上报最多派发一条回收指令。排队或派发后超过 5 分钟未获确认，状态显示过期。平台和主机会再次核对占用。主机收到的指令仅有 10 秒有效期，只按完整 ID 非强制删除目标，保留父层。看到成功回执才可确认本次回收。复核受阻时检查保护原因，失败或过期时重新核实主机实际状态。不要按旧页面反复提交，也不要用全局清理命令处理未知镜像。

## 构建依赖缓存

平台模板使用 Maven、npm、pnpm 和 pip 的离线选项。依赖可随固定摘要的镜像预置，也可由 Worker 部署配置 `SPK_WORKER_DEPENDENCY_ROOT`，按「镜像引用的 64 位 SHA-256／模板名」保存缓存。例如 Maven 放本地仓库文件，npm 放 npm cache，pnpm 放 store，Python 放 wheel 文件。Worker 将匹配目录只读挂入构建容器。Maven、npm 和 pnpm 将其复制到本轮工作目录以供工具写入。缺少依赖时本次构建会失败，管理员可在可信环境补齐缓存后重试。

需要审批后仍能使用同一份依赖时，在可信环境把缓存目录中的内容打成 `.tar.gz`，计算归档的 SHA-256，并以 `archives/<SHA-256>.tar.gz` 发布到 `SPK_WORKER_DEPENDENCY_ROOT` 下。归档根目录使用模板原有的缓存目录布局。实际执行构建的 Worker 或 Java 本地调度账号需要有读取权限。

在对应的流水线步骤填写「依赖归档 SHA-256」并保存、审批修订。预览显示完整摘要，固定归档需 v8 或更新版本。在每次执行该步骤前，Worker 校验归档摘要，将解压内容只读挂载到 `/dependency-cache`，并在阶段日志记录实际摘要。归档缺失、损坏或摘要不符时，该步骤失败。更换依赖时，将新归档按新摘要入库并审批新修订。未填写摘要的步骤沿用原有的镜像及模板缓存。API 字段为 `stages[].dependencyArchiveSha256`。

在「构建资源 → 依赖归档」可上传本地 `.tar.gz`，可选填预期 SHA-256。平台检查压缩完整性、归档路径和条目类型，以计算出的 SHA-256 保存。重复提交相同归档会返回已有记录。复制列表中的摘要后，在对应流水线步骤固定它。归档只包含普通文件和目录，例如从缓存根目录执行 `tar -czf dependencies.tar.gz -C cache .`。默认允许上传 512 MiB，解压数据校验上限为 4 GiB。

从 pnpm 10 的 store 创建依赖归档时，保留包索引与内容文件，排除 `v10/projects` 中指向取包工作目录的符号链接。Linux 上可执行 `tar --hard-dereference --exclude='./v10/projects' -czf dependencies.tar.gz -C /path/to/pnpm-store .`。在目标平台对应的构建环境预取依赖，以准备锁文件要求的可选平台依赖。

在 Java 服务与执行构建的 HTTP Worker（或同进程 Java 调度）的部署环境设置同一个 `SPK_BUILD_DEPENDENCY_ARCHIVES` 绝对路径。systemd 单机可使用 `/var/lib/sspks-platform/dependency-archives`。目录所有者为平台服务账号，组为 Worker 账号的组，权限设置为 `2750`。平台写入归档时使用 `0640`，Worker 通过组权限读取。中间目录需允许 Worker 遍历。已有 `SPK_WORKER_DEPENDENCY_ROOT/archives` 继续可读。容器部署将同一卷以可写方式挂给平台，以只读方式挂给 HTTP Worker。

管理 API 为 `GET /api/admin/build-dependencies` 和 `POST /api/admin/build-dependencies`。上传直接发送文件作为 `application/gzip` 请求体，带上 `Content-Length`，可用 `X-Dependency-SHA256` 声明预期摘要。上限可在[目录与上传设置](runtime-settings.md)调整，受 `SPK_BUILD_DEPENDENCY_UPLOAD_BYTES` 约束，同时确认反向代理允许该请求大小。上传流直接写入归档卷中的临时文件。

镜像有固定的 HTTPS 下载地址时，可提前将已锁定的归档拉进同一个缓存。平台服务配置 `SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS`，填允许的 HTTPS 来源，多个来源以逗号分隔。来源包含主机和非默认端口，例如 `https://artifacts.example.com:8443`。配置后，在「构建依赖归档」使用「从 HTTPS 镜像预取」，填写直接下载的 URL 和预期 SHA-256。镜像应返回 HTTP 200、原始 tar.gz 字节和准确的 Content-Length。

认证镜像可通过平台服务环境配置 `SPK_BUILD_DEPENDENCY_MIRROR_TOKENS`，每项格式为 `https://artifacts.example.com=令牌`，多个条目以逗号分隔。令牌按 HTTPS 来源绑定。可用 `SPK_BUILD_DEPENDENCY_HTTPS_PROXY=http://proxy.example.com:3128` 为该类请求单独配置 HTTP CONNECT 代理。平台验证 HTTPS 证书、拒绝重定向，并按上传归档相同的容量及 SHA-256 规则保存。镜像地址、令牌和代理留在平台控制进程中，Worker 仅读取校验后的归档。接口为 `POST /api/admin/build-dependencies/fetch`，JSON 字段为 `url` 和 `sha256`。

在「上游资源 → Git 项目配置」检测已保存的 GitHub Release 后，带 SHA-256 的非 SPK 附件提供「准备构建依赖」。平台重新核对 Release Tag、固定提交、文件名、大小和原始摘要，然后将原文件封装到现有离线归档。页面显示归档摘要，将其填入构建步骤的依赖归档字段并审批。步骤从 `/dependency-cache/<附件文件名>` 读取原文件，`/dependency-cache/.spk-release.json` 保存发行标签、提交、下载地址、大小和原始摘要。ZIP 等上游压缩包保留原始字节，由已审批的构建步骤决定如何读取。

## 通过工作台从锁文件准备离线依赖

在画布中添加「环境依赖」，用多条记录配置 npm、Python 和其他归档。在 Git 项目中，将「资源来源」输出的 `repository` 和 `commit` 绑定到各依赖的仓库及提交输入。锁文件路径相对于该提交，也可绑定其他节点输出。在构建步骤声明「工作流归档输入」，审批后将对应依赖输出绑定到同名输入。

- npm 使用 `package-lock.json` v2/v3，按锁定 URL 和 SHA-256、SHA-384 或 SHA-512 摘要准备缓存。已有 npm 构建模板会从归档执行 `npm ci --offline`。使用自定义构建步骤时，将缓存复制到阶段可写目录，并将该目录传给 npm 的 `--cache` 参数。仓库内工作区链接继续由 npm 处理，远端 Git 依赖和无完整性摘要的包须用其他准备方式。
- Python 使用 `uv.lock` v1，选择标准 CPython ABI 与 Linux x86_64 或 aarch64。可以只收录 wheel，也可以在没有匹配 wheel 时收录带锁定 URL 和摘要的源码包。工作流产物根目录可作为 pip 的 `--no-index --find-links /dependency-cache` 来源。安装清单可由构建环境对同一提交执行 `uv export --frozen` 获得，依赖分组和标记仍按项目配置决定。源码包的编译工具和后端需在断网构建环境中提前提供。
- 「读取源码字段」支持 JSON Pointer、TOML 点分键和单行字面量赋值。例如可将该节点指向 `version.py`，选择「键值赋值」并填写 `FRONTEND_VERSION`。把输出 `text` 绑定到「解析指定发行版」的 Tag，再取得对应的前端发行附件。此节点只读取 Git 文件，适用于其他项目的版本号和配置值。

依赖准备默认访问 npm 的公共包源和 PyPI 的文件存储，并可使用已授权的 HTTPS 镜像。下载校验失败时节点报错。归档内的 `.spk-dependencies.json` 保存锁文件 SHA-256、文件地址和校验值。Python 归档还列出当前目标未收录的包，便于区分不适用的依赖分支和待补齐的输入。

## 隔离 BuildKit 构建

需要调用 `docker buildx build` 的项目可以复用「隔离 BuildKit (Bash)」步骤。在流水线的「构建与测试」中编辑构建配方，选择该执行器，填写固定的客户端镜像、仓库构建入口命令及归档产物路径。客户端镜像应包含 Bash、Git、Docker CLI、Buildx 和项目脚本需要的解释器。保存并审批配方后，在节点中选中修订。资源来源选择 Git Tag，连接「生成 SPK」，首次验收从页面手动运行，按节点查看实际提交、构建日志及草稿结果。

启用此能力的专用 Linux amd64 Worker 需支持非特权用户命名空间。部署时用 `SPK_BUILDKIT_IMAGE` 指定已缓存在本机的官方 rootless BuildKit 镜像摘要或完整镜像 ID，镜像用户为 1000:1000。`SPK_BUILDKIT_MEMORY_GIB` 控制单个构建后台的内存上限，默认 2 GiB。脚本容器沿用 1 GiB 上限。每个步骤启动独立的 rootless BuildKit，使用该步骤网络命名空间内的回环端点和独立存储，任务清理时移除。后台的 seccomp 和 AppArmor 配置允许 rootless 嵌套构建，请在专用构建节点启用。脚本容器保持原有权限，并通过 Buildx remote 驱动连接后台。[BuildKit rootless 运行说明](https://github.com/moby/buildkit/blob/master/docs/rootless.md)

`SPK_BUILDKIT_SNAPSHOTTER` 默认 `native`。确认构建卷支持无根 OverlayFS 挂载和写入时，可配置 `overlayfs` 以减少构建层复制，也可设为 `auto` 由 BuildKit 选择。

`SPK_BUILDKIT_CLIENT_MEMORY_GIB` 设置 BuildKit 客户端容器内存上限，默认 1 GiB，可配置为 1 至 16 GiB。大型本地导出会消耗客户端内存。分配时为 BuildKit 后端、客户端及其他容器合计预留足够的 Worker 内存。

管理员可将 `SPK_BUILDKIT_CONFIG` 设置为 Worker 宿主机上只读的 buildkitd.toml 绝对路径，在其中配置 registry 镜像。配置文件须可供后台用户读取，并由部署管理员维护。使用镜像时，出口代理也须允许其认证和镜像层下载域名。

默认断网。需要联网的配方由部署方配置专用的 Docker 内部 IPv4 bridge（`--internal` 和 `com.docker.network.bridge.gateway_mode_ipv4=isolated`，旧版 Docker 可设置 `com.docker.network.bridge.inhibit_ipv4=true` 禁止向网桥分配宿主地址），仅连接受控出口代理及构建任务。`SPK_BUILDKIT_NETWORK` 指向该网络，`SPK_BUILDKIT_PROXY` 指向网络内的 HTTP 代理，例如 `http://egress:3128`。代理按项目依赖所需域名放行，并拒绝宿主、内网和元数据地址。配方不能更换出口网络。节点仅在本地镜像和网络检查通过后声明 BuildKit 能力，普通 Worker 继续领取已有任务。源码步骤需要真实 Git 提交，以便脚本校验 HEAD。脚本可通过 `SPK_SOURCE_REF` 和 `SPK_SOURCE_COMMIT` 读取本次任务锁定的引用和提交，仅有归档树时会给出错误提示。

## Java 本机构建

构建队列由独立的 Java 调度器轮询。

Linux 单机部署可设置 `SPK_LOCAL_BUILD_ENABLED=true`。Java 每 15 秒检查一次队列，空闲时最多执行一个任务，并在构建期间续租。执行器使用已审批的流水线和固定源码提交，沿用现有的 Docker 构建与 SPK 组包脚本。阶段、日志和产物由 Java 写回平台，成功产物入库为草稿。

systemd 发布包已将构建工具安装到默认目录 `/opt/sspks-platform`。从源码试跑时，可以把 `SPK_LOCAL_BUILD_TOOLS` 指向仓库的 `worker/` 绝对路径。默认从 `PATH` 查找 `python3`，也可用 `SPK_LOCAL_BUILD_PYTHON` 指定解释器。托管流水线需要 Python 支持 `tarfile.data_filter`。构建状态目录默认为 `./data/local-build`，可通过 `SPK_LOCAL_BUILD_STATE` 指定，目录需由平台运行账号独占。

启用前让平台运行账号访问自己的无根 Docker，并准备固定摘要的构建镜像。平台服务默认用 `ProtectHome=true` 隐藏 `/run/user`。如果 Docker 套接字在该目录下，可以用 `systemctl edit sspks-platform.service` 添加以下覆盖，把 `1234` 换成平台账号的实际 UID。[systemd ProtectHome 说明](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html#ProtectHome=)

```ini
[Service]
ProtectHome=tmpfs
BindReadOnlyPaths=/run/user/1234
```

在 `/etc/sspks-platform.env` 配置 `DOCKER_HOST=unix:///run/user/1234/docker.sock`、`XDG_RUNTIME_DIR=/run/user/1234` 和该模式的开关。Git 代理、证书、镜像和缓存沿用现有构建变量。等待外部 Worker 结束当前任务后停用 `sspks-build-worker.timer`，再重启平台。使用 `journalctl -u sspks-platform.service` 查看执行器诊断。常规 Compose 部署可继续配合外部 Worker。

## 仓库内的构建脚本

Linux 构建节点可以用专用非 root Worker 账号运行 `worker/build-spk.sh CHECKOUT COMMIT_SHA IMAGE_DIGEST_OR_ID OUTPUT_SPK`。管理员预先准备可信的本地 Git checkout 和支持当前目标架构的构建镜像，并提供完整提交 SHA，以及镜像仓库摘要或离线导入后核对的完整镜像 ID。使用无根 Docker 时，容器 UID 0 映射到专用宿主 Worker 的非 root UID，容器仍禁用 capabilities 和提权。该提交内的 `.spk/build.sh` 接收一个输出路径参数，负责将 SPK 写入该路径。构建脚本可以用 `/tmp` 暂存中间文件。

验证这条入口时，把[最小测试配方](../../examples/repository-script/.spk/build.sh)放到测试仓库根目录下的 `.spk/build.sh`，提交后使用对应的完整提交 SHA。它只生成固定 ID 和版本的测试归档。原有应用脚本仍需自行生成真实载荷和有效的 `INFO`。

使用仓库自带的 `.spk/build.sh` 时，可填写「预期 SPK 版本」，与托管流水线共用同项目的排队版本占用。构建脚本自行产生版本，回传时读取包内 INFO 比对。尚无预期版本时可留空，入库仍校验包标识、版本和架构的内容冲突。

仓库脚本出包也受项目部署策略约束。「原生优先」和「必须原生」下，`INFO` 或 `conf/PKG_DEPS` 的 Docker 或 Container Manager 依赖及 DSM 的 `docker-project` 资源都会使校验失败。升级时一并更新 Java 服务和构建执行脚本。旧执行脚本仍可领任务，Java 服务会在入库时拒绝不符合策略的产物。

构建来源详情显示升级后 Worker 回传的 `.spk/build.sh` SHA-256。仓库脚本出包后，Worker 在 `validate-spk` 阶段校验 INFO、应用载荷和 gzip 完整性，再读取配方摘要并上传。部署 Worker 时一起更新 `build-worker.py` 与 `build-spk.sh`。旧 Worker 仍可回传 SPK，历史任务没有配方摘要时只展示已有的来源字段。

## 升级已有 Worker 的资源缓存配置

旧版单实例服务启用了 `ProtectSystem=strict`，可能无法写入默认的用户缓存目录。升级前在 `/etc/sspks-worker.env` 中设置 `SPK_WORKER_RESOURCE_ROOT=/var/lib/sspks-build-worker/resources`。此路径位于服务的 `StateDirectory=sspks-build-worker` 内，首次使用时由 Worker 创建，权限为 `0700`。新版服务和[多实例池配置](../../deploy/systemd/sspks-worker-pool.conf)已带此默认值。已有自定义缓存目录时，保留环境文件中的配置并确认该目录在服务中可写、仅 Worker 账号可访问。

## 升级已有 Worker 的日志配置

应用升级脚本会替换 Worker 程序。已有实例的 systemd 单元由部署者维护。若现有单元未将标准输出和标准错误写入 journal，可运行 `sudo systemctl edit sspks-build-worker.service`，设置以下覆盖项：

```ini
[Service]
StandardOutput=journal
StandardError=journal
```

运行 `sudo systemctl daemon-reload`，并用 `systemctl show sspks-build-worker.service -p StandardOutput -p StandardError` 核对两个值都为 `journal`。配置在定时器下一次启动 Worker 时生效。

## 按任务查询构建输出

管理员可在「构建任务记录 → 阶段时间线」按尝试查看输出预览，或下载 gzip 日志。每个任务最多保留最近十份回传日志。预览接口为 `GET /api/admin/builds/{id}/logs`，归档下载为 `GET /api/admin/builds/{id}/logs/{attempt}/download`，均需管理员登录。

平台启动后每五分钟按构建尝试的 UTC 结束时间清理过期日志预览和归档，每批最多 32 份。默认保留 30 天，可通过 `SPK_BUILD_LOG_RETENTION_DAYS` 配置 1 至 3650 天，重启服务生效。构建状态、时间线、镜像记录、套件文件和审核记录仍可查询。缺少结束时间的历史日志继续按每任务十份的上限保留。systemd journal 的保留期由服务器配置管理。

### 核对项目测试结果

「构建任务记录」和流水线节点详情都按尝试显示「项目测试」。`GET /api/admin/builds/{id}/progress` 的 `projectTests.current` 提供本次结果，`attempts` 记录最近十次有阶段记录的结果。切换尝试可核对当次通过的测试步骤数。重试等待期间，前一次结果仅归入历史。

| 页面状态 | 判定依据 |
| --- | --- |
| 未配置 | 任务锁定的构建修订没有独立 `test-shell` 阶段。普通编译命令中夹带的测试不会单独计数 |
| 等待执行、等待结果、执行中 | 任务排队或执行中，心跳进入已声明的测试阶段时显示执行中 |
| 通过 | 当次阶段记录确认所有测试步骤均成功。后续上传或组包仍可能失败 |
| 失败 | 测试步骤执行失败。可在同一尝试的时间线中查看对应输出 |
| 已跳过 | 前序步骤失败导致未到达测试、领取前取消，或组包复用了已构建的应用归档。复用时请查上游应用构建节点 |
| 未确认 | 已配置测试，但缺少本次完整阶段记录，或任务运行中取消、超时。仅有编译结果不足以确认测试通过 |

以上状态只说明项目构建阶段的测试执行情况。套件结构校验、安装和升级演练另见[自动验收](../verification/automatic-acceptance.md)。

### 按任务定位系统日志

管理台的「构建任务记录 → 阶段时间线」可查看固定提交、镜像、配方和每次尝试的阶段耗时。systemd Worker 每次运行最多领取一个任务，将阶段标记和继承的子进程输出写入服务器日志。按任务 ID 找到对应的 systemd 调用 ID，再读取该次运行的输出。任务重试时可能有多个调用 ID。

打开排队、运行或取消中的任务时，时间线会刷新任务状态。执行端每次心跳上报当前阶段，自定义步骤显示审批修订中的名称。任务结束后，界面自动读取本次的阶段历史和日志。旧版执行端只上报任务状态。

```bash
task_id='<构建任务 ID>'
sudo journalctl -u sspks-build-worker.service -o json --no-pager |
    jq -r --arg marker "Build ${task_id} stage=claimed" \
        'select(.MESSAGE == $marker) | ._SYSTEMD_INVOCATION_ID // empty' |
    sort -u

sudo journalctl -u sspks-build-worker.service \
    _SYSTEMD_INVOCATION_ID='<选定的调用 ID>' --no-pager
```

带凭证的 Git 操作会抑制子进程错误输出，避免写入凭证。构建输出的保留期由服务器 journald 配置决定。

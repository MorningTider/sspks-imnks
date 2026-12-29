# 构建网络、版本目录与离线复用

[运维首页](README.md) · [工作台管理](../platform/administration.md) · [自动构建设计](../development/automatic-build.md) · [Worker 运行手册](worker.md)

**预览失败时先确认谁在访问哪个站点。** 平台选择工具版本并锁定镜像摘要，Worker 在目标架构的 Docker 引擎上准备镜像和依赖。前者的查询成功不能证明后者能下载全部镜像层。排障时分别记录版本目录、查询出口、目标架构、核验时间和 Worker 名称。

| 要解决的问题 | 从哪里开始 |
| --- | --- |
| 平台访问外部站点超时，或只有某类请求需走代理 | [一、分别配置六类出口](#一分别配置六类出口) |
| Docker 已配置加速，预览仍然失败 | [二、核验并切换版本目录](#二核验并切换版本目录) |
| 限流、临时断网、重复查询 | [三、同步与复用目录缓存](#三同步与复用目录缓存) |
| 新项目接入、升级语言版本或保留旧配方 | [四、预设和修订如何复核](#四预设和修订如何复核) |
| 需要复现错误、回滚或核对接口 | [五、诊断与恢复](#五诊断与恢复) |

```mermaid
flowchart LR
    A[固定提交和工作目录] --> B[工具声明与目标架构]
    B --> C{可用环境预设}
    C -->|唯一匹配| D[锁定预设镜像与工具]
    C -->|多项匹配| E[消除歧义]
    C -->|没有匹配| F[当前授权目录与出口]
    F --> G{同一查询的缓存}
    G -->|有效| H[锁定工具和架构摘要]
    G -->|未命中或已过期| I[查询目录并校验]
    I -->|成功| H
    I -->|临时故障且允许复用| H
    I -->|无法验证| J[停止并显示原因]
    D --> K[保存配方修订]
    H --> K
    K --> L[领取任务并验证本次出口]
    L --> M[Worker 检查本地镜像和依赖]
    M --> N[执行隔离构建并回报证据]
```

上图描述新项目的自动接入。单独点击「预览匹配」到返回匹配结果为止。它可以写目录缓存，不会保存配方、创建构建任务或访问 NAS。已有自动锁的复核优先检查原锁。

## 一、分别配置六类出口

### 登记部署边界

已有合适的授权标识时，直接到工作台选择。新增或变更允许访问的地址时，在相关服务的部署环境登记，再让相应服务重新加载环境。独立 Worker 和运行受管实例池的管理进程有各自的环境。先排空在途任务，按[部署流程](operations.md)更新，核对服务健康与 Worker 心跳。Compose 只传入 [compose.yaml](../../compose.yaml) 明确映射的变量。

下例使用虚构地址。实际配置只保留已经核准且可访问的端点。若只使用官方目录，可不配置镜像站、下载域名和默认来源。

```dotenv
SPK_APPROVED_PROXIES=office=http://proxy.example.org:3128,backup=http://egress.example.org:8080
SPK_TOOLCHAIN_MIRRORS=edge=https://registry.example.org
SPK_TOOLCHAIN_CDN_HOSTS=edge=layers.example.org
SPK_TOOLCHAIN_DEFAULT_SOURCE=@official
SPK_TOOLCHAIN_PUBLIC_ENABLED=true
SPK_BUILD_IMAGE_REGISTRIES=docker.io,mcr.microsoft.com
SPK_TOOLCHAIN_CACHE_MINUTES=15
SPK_TOOLCHAIN_OFFLINE_HOURS=24
```

| 变量 | 位置和约束 |
| --- | --- |
| `SPK_APPROVED_PROXIES` | 平台与实际使用该代理的 Worker。以逗号分隔，标识为 1 至 64 个英文字母、数字、下划线或连字符且不重复。值为支持 CONNECT 的 HTTP 代理，显式端口 1 至 65535。禁止账号、密码、路径、查询参数和片段 |
| `SPK_TOOLCHAIN_MIRRORS` | 平台登记候选镜像站，标识格式与代理相同。用于镜像拉取时，Worker 也必须登记相同标识和可信端点。值为 HTTPS 加小写完整域名，省略端口和末尾斜线，不接受 IP、凭据、路径、通配符及 `.local`、`.localhost` 后缀。仅登记不会切换已有目录或拉取策略 |
| `SPK_TOOLCHAIN_CDN_HOSTS` | 平台。每个已登记镜像站最多绑定一个精确的小写 HTTPS 下载域名，格式为 `标识=域名`，不写协议、端口或路径，不接受 `.local` 和 `.localhost` 后缀。无跳转时留空 |
| `SPK_TOOLCHAIN_DEFAULT_SOURCE` | 平台没有已保存选择时使用。留空或 `@official` 选官方目录，也可指定已批准且已核实的镜像站标识。默认值本身不会触发工作台的下载能力测试。工作台已保存的选择优先 |
| `SPK_TOOLCHAIN_PUBLIC_ENABLED` | 平台和 Worker 分别控制公共工具链。设为 `false` 后不能依靠旧缓存或镜像站恢复该能力。内网环境可配置本地预设 |
| `SPK_BUILD_IMAGE_REGISTRIES` | 原始镜像仓库的许可范围。已有清单应保留原来仍需要的仓库。Docker Hub 官方模板使用 `docker.io`，.NET SDK 使用 `mcr.microsoft.com`。镜像站另行授权，不能替代原始仓库许可 |
| `SPK_TOOLCHAIN_CACHE_MINUTES`、`SPK_TOOLCHAIN_OFFLINE_HOURS` | 平台目录记录的有效时间与离线复用上限，详见第三节 |

### 选择并测试

进入「系统管理 → 服务连接与代理 → 网络出口」。也可从「构建配置 → 构建环境 → 工具目录」点击「配置网络」。先逐行选择并「测试连接」，确认站点、响应、尝试次数、耗时和时间后保存策略。未保存的选择只影响本次测试。

| 业务与策略字段 | 实际客户端和默认行为 | 「测试连接」的目标 |
| --- | --- | --- |
| Git 源码 `gitProxy` | 平台 Git 版本检测、读取固定提交和 Worker 的 HTTPS Git 子进程各自沿用 `SPK_GIT_HTTPS_PROXY` | `github.com` |
| GitHub API 与发行附件 `githubProxy` | 平台 API、发行附件及 Worker 允许的公开源码归档回退、固定 Release 下载。平台默认按 JVM 出口，Worker 归档默认直连，固定附件沿用 Worker 下载配置 | `api.github.com/rate_limit` |
| 工具版本目录 `toolchainProxy` | 平台查询镜像版本和辅助工具元数据。沿用 `SPK_TOOLCHAIN_HTTPS_PROXY`，未定义时回退到 `SPK_BUILD_DEPENDENCY_HTTPS_PROXY` | 当前版本目录的 Go 标签接口。检测仅确认连接，模板的架构、摘要与文件仍须单独核验 |
| Docker 镜像拉取 `imageMirror` | 选择「沿用 Docker 引擎」或已授权镜像站标识。Worker 保留仓库路径和摘要，仅替换 Docker Hub 官方镜像的主机部分 | 平台直连所选镜像站的 `/v2/`，默认检查 `registry-1.docker.io` |
| 编译依赖下载 `dependencyProxy` | 平台依赖下载默认用 `SPK_BUILD_DEPENDENCY_HTTPS_PROXY`。Worker 自动依赖与固定 HTTPS 下载默认用其 `SPK_TOOLCHAIN_HTTPS_PROXY`。平台登记的公共依赖镜像要求直连 | `registry.npmjs.org` |
| 外部套件源（含群晖官方）`externalProxy` | 平台访问部署允许的第三方目录及包地址，默认沿用 `SPK_EXTERNAL_HTTPS_PROXY`。第三方源仍受 `SPK_EXTERNAL_CATALOG_HOSTS` 和 `SPK_EXTERNAL_PACKAGE_HOSTS` 限制。群晖官方依赖检查只用固定的目录和文件域名 | 已配置的首个第三方目录主机。未配置时不发请求 |

除 Docker 拉取外，选项包括沿用部署、明确直连和授权代理。接口分别用 `null`、`@direct` 和标识表示。测试只从平台向代表站点发起 HTTPS 请求，不跟随跳转，不发送项目凭据。超时、连接失败、HTTP 408 或 5xx 等情况最多再试一次。401、403、407 提示核对授权，429 提示限流。每类业务在本次平台启动期间只保留最近一次检测，切换选择后不会把另一个出口的结果显示为当前结果。

**生效范围**　保存工作台策略无需重启。新请求和新租约使用新选择，在途任务继续使用已领取的策略。平台只把当前任务需要的出口标识随租约下发。Worker 在本机解析授权地址，构建脚本拿不到这组代理配置。独立镜像预热不需要 Git 和依赖代理。授权撤销后应先改选仍可用的出口，不能依赖远程机器残留的旧环境值。普通构建容器仍断网，[隔离 BuildKit 的受控网络](worker.md#隔离-buildkit-构建)另行配置。

## 二、核验并切换版本目录

「Docker 版本目录」负责确定版本和摘要。「Docker 镜像拉取」负责按已知摘要获取内容。Docker 引擎配置的加速器不会自动进入版本目录。启用自建目录意味着信任该站点返回的标签与摘要关系，应先核实运营方和同步策略。摘要校验能发现内容不匹配，不能单独证明该站点与官方发布者一致。

1. 在「构建配置 → 构建环境 → 工具目录」选择支持自动匹配的 Docker Hub 模板和目标架构。例如选择 `go`、`linux/amd64`，留空版本要求代表不限版本。仅预设模板和 .NET SDK 不走 Docker Hub 镜像站检测。
2. 点击「配置版本目录」展开「检测与切换镜像源」，选择已登记的镜像站，点击「检测能力」。检测使用模板对应的固定仓库和目标架构，选择不同模板或架构时应重新检测。
3. 逐项查看「版本标签」「目标架构」「清单摘要」「配置与镜像层下载」。「检测能力」不会改变来源。点击「核验并启用」会重新检查，成功且出口未变时才保存。「恢复官方目录」会直接恢复官方来源，切回后需重新预览以确认连通性。已保存的流水线保持原修订。
4. 若还要加速下载，单独在网络出口中选择 Docker 镜像拉取来源。到「构建环境 → 镜像缓存」按固定摘要预热，核对实际配置 ID 和架构。对实际使用的其他模板与架构分别验证。

### Mac 上如何登记可直连的镜像站

「配置版本目录」列出本机部署允许使用的来源。若只有官方目录，先由部署管理员在平台启动环境登记候选。使用独立安装账号的 Mac 以该账号的 `~/Library/Application Support/SSPKS Platform/config.env` 为准。先备份文件，保留原有变量和访问权限。以下是格式示例，请换成经过核对的地址。

```sh
export SPK_TOOLCHAIN_MIRRORS=edge=https://registry.example.org
export SPK_TOOLCHAIN_CDN_HOSTS=edge=cdn.example.org
```

配置文件和镜像层没有跨站跳转时，省略第二行。多站在变量内用逗号分隔，保留已登记项。确认无在途任务后按[部署流程](operations.md)重新启动平台。仅切换标签查询无需更改 Docker 或 Worker。若还要将这个标识用于 Worker 拉取，须在实际执行机的启动环境单独登记同一镜像站。

在「系统管理 → 服务连接与代理」检查工具版本目录出口。要验证直连能力，选择直连或确认部署未设代理。回到「构建环境 → 工具目录」选择模板和架构，再按上面的步骤核验。最终点击「重新检测」确认显示目标主机、直连和实时查询，第二次普通预览可复用有效缓存。若仍显示官方主机，请核实平台进程已加载变量、站点已启用、工作台是否保存了优先级更高的选择。对已完成能力测试且没有保存选择的部署，可以用 `SPK_TOOLCHAIN_DEFAULT_SOURCE=edge` 指定初始目录。

### 镜像站要满足的协议

官方标签查询见 [Docker Hub 标签接口](https://docs.docker.com/reference/api/hub/latest/operations/ListRepositoryTags/)。对接镜像站时，可对照 [Registry 身份验证](https://docs.docker.com/reference/api/registry/auth/)和 [OCI Distribution 规范](https://github.com/opencontainers/distribution-spec/blob/main/spec.md)核对请求。平台只使用其中一部分能力，并限制授权和跳转范围。

- 读取固定仓库的 `tags/list`，过滤稳定版并按模板匹配。每次最多检查排序后的 5 个候选标签，从多架构索引选择 Linux 目标子清单。只有拉取能力、没有标签或索引的站点不能作为版本目录。
- 校验子清单 SHA-256，再校验配置文件摘要和配置内的系统、架构。启用检测还会从清单中选最小的正长度层。该层不超过 8 MiB 时完整核验长度和 SHA-256，更大时只试读开头 64 KiB。试读成功仅证明该层可以开始下载。完整拉取和平台核验交给 Worker 与 Docker。
- 收到 401 时只接受本站 HTTPS 认证端点签发的匿名、单仓库 pull 令牌。配置文件和层的 blob 请求可通过 302 或 307 跳转一次到已登记的精确 CDN 域名，不携带仓库令牌。标签、清单和认证请求不跟随跨站跳转。
- 自动拉取保留 `docker.io/library/仓库@sha256:摘要` 的路径与摘要。Worker 先检查本地原始引用，再检查所选镜像站的引用，均未命中才向指定站点拉取。失败不会切换到其他源。私有仓库、非官方命名空间、.NET 和本地镜像 ID 不作此替换。npm、PyPI、Composer 等辅助工具的元数据仍需要各自站点可用。

## 三、同步与复用目录缓存

「版本目录与本地缓存」显示当前授权范围内的有效条目、可离线复用条目、核验时间和同步进度。这里存的是工具版本与摘要的匹配结果。镜像层在 Docker 引擎中，依赖文件由 Worker 缓存或从已校验归档提供。三者应分别准备。

| 操作 | 行为 |
| --- | --- |
| 刷新状态 | 读取本地统计和当前选择，不触发目录查询。进度刷新频率仅影响浏览器 |
| 预览匹配 | 先看兼容预设，再查授权范围内同一查询的有效记录。没有有效记录时联网校验，临时故障才可能使用过期记录 |
| 重新检测 | 仍优先匹配预设。进入公共目录分支后强制联网，失败直接报告，不用历史结果掩盖失败 |
| 同步目录 | 后台强制复核当前条目，并发点击合并为一个任务。当前范围无记录时按已启用模板分别查询 amd64 和 arm64，不附版本约束 |
| 后台同步 | 启动约 5 分钟后开始，每 5 分钟检查已过期的授权查询。空目录不自动扫描。某仓库发生暂时故障，本轮后续同仓库查询可跳过并计入失败数 |

缓存范围由版本来源、出口策略、实际代理、模板、目标平台和工具约束共同决定。相同模板的不限版本预热不能替代指定版本的查询。平台在 SQLite 的 `spk_toolchain_cache` 中保存至多 128 条最近核验结果，不保存原始索引或项目证据。重启后仍可复用记录，后台同步进度和最近一次批次统计重新开始。

| 状态 | 判断依据与使用条件 |
| --- | --- |
| `LIVE` | 在线核验成功并写入记录 |
| `FRESH` | 自最近成功核验起默认 15 分钟内。有效期限制在 1 至 1440 分钟之间 |
| `STALE` | 有效期已过，仍在最近成功核验后的离线窗口内。仅普通解析遇到 DNS、连接、超时、限流或暂时性服务错误时可复用，页面保留警告 |
| `EXPIRED` | 离线窗口也已结束，只能重新在线核验或提供可信预设 |

离线窗口默认从**成功核验时**开始算 24 小时，设置范围 0 至 168 小时。将其设为 0 可禁止过期复用，不会缩短有效期。例外复用不会刷新核验时间。证书、身份认证、异常跳转、内容或摘要错误等不可用历史结果兜底。切换源、变更出口或撤销授权以后，旧范围的记录不会跨范围生效。离线演练应提前用目标架构与实际版本要求预览，并在目标 Worker 准备对应镜像和依赖，确认源码也可获得。

## 四、预设和修订如何复核

在「构建环境 → 环境预设」登记共享执行器、目标平台、镜像、工具的确切版本和需要的资源上限。预设要有对应的本地镜像。选择「上游资源 → 自动接入」时，平台按固定提交各工作目录的声明匹配，项目名称不参与选型。

- 初次匹配找到唯一兼容预设时优先使用它。符合条件的预设超过一个时停止，需明确选择或消除重叠。没有匹配时，只有已启用的自动模板才能访问可信目录。
- 自动匹配到工具版本齐全且无固定依赖归档的预设，可将来源和工具锁随步骤保存。新提交仍满足原锁时继续用旧镜像。要求改变时只在同类、同架构且不含固定归档的预设内重选，找不到就停止。不会因本地预设缺失自动开启公共下载。
- 公共目录锁不再满足要求时走当前授权目录重新解析。发生变化时生成派生配方，绑定到本次运行快照。旧修订、在途任务、手动固定镜像、早期没有自动来源标记的预设和固定归档继续保留原输入。要改为自动复核需重新分析并保存新修订。
- 「流水线版本锁定记录」展示最近 50 条已保存的工具锁。名称来自各项目的步骤。多个 BuildKit 步骤共用同一客户端镜像并不说明项目编译器相同，内层工具依据见构建日志的「准备并核验工具链」。

复核实现、流程图和测试入口见[自动构建设计](../development/automatic-build.md)。

## 五、诊断与恢复

### 按失败阶段排查

| 症状或错误码 | 检查和恢复步骤 |
| --- | --- |
| 「可信工具目录暂时不可用」或 `0040088` | 先核对当前目录和出口，再用相同模板、架构和版本要求重新检测，记录具体故障。只有 Docker 引擎加速器时仍可能无法查询标签 |
| 预览失败，`0040093` 至 `0040095` | 依次为超时、域名解析、连接失败。记录页面的来源、出口、模板和架构。点击「配置网络」测代表站点，再对实际目录「重新检测」 |
| `0040096`、`0040097`、`0040100` | 分别检查授权或代理认证、TLS 证书链、部署代理格式。不要关闭证书校验或把口令放进代理地址 |
| `0040098`、`0040099` | 限流或上游服务异常。减少重复强制检测，优先用普通预览核对可用记录。服务恢复后再同步 |
| `0040101`、`0040102` | 非许可跳转或数据异常。核对 CDN 精确域名、仓库路径、索引格式、配置或镜像层摘要。无法确认站点时恢复官方目录 |
| `0040103`、`0040104` | 核验期间出口改变或缓存记录异常。刷新来源状态，确认策略后再次检测。持续失败时检查平台日志和数据库可写性 |
| `0040086`、`0040087`、`0040089`、`0040090` | 分别为不支持的声明、无匹配版本或架构、多个预设匹配、约束冲突。核对工作目录、锁文件、目标架构与版本要求，按需补预设 |
| `0040110` | 原预设不再符合新声明。添加同架构且无固定归档的兼容预设，或重新审批构建步骤 |
| `0040105`、`MIRROR_UNAVAILABLE` | 前者表示平台已撤销本次租约所需出口，后者表示 Worker 无法解析镜像站标识。核对两端授权，改选有效出口后重新领取或重试预热 |
| `0040106` | 代理或镜像站标识无效或授权已撤销。检查部署环境中的登记，再到网络出口改选。若撤销的是版本目录，恢复官方目录或核验其他已授权镜像站 |
| 能列标签，但无法核验或构建 | 按顺序核对架构索引、子清单、配置、最小层及完整镜像拉取。检查目标 Worker 的 Docker 日志、网络、空间与目标平台。若镜像已准备好，继续看[依赖归档和离线输入](automatic-dependencies.md) |

回退时先选择仍可用的网络出口并保存，再按需恢复官方目录，复核预览及目标 Worker 的固定摘要。确认没有在途任务依赖旧端点后再清理部署授权。切换目录不会改写既有配方，也不会撤销发布记录。排障证据只保留时间、请求类型、错误码、目标架构、出口标识和修订号，勿附带认证头、令牌或临时下载链接。

### 开发与集成入口

以下接口均要求管理员权限。写操作沿用工作台的会话与 CSRF 校验。读取成功时从统一响应的 `data` 中取值，失败时保留 `errorCode` 和 `msg`。

| 接口 | 用途和副作用 |
| --- | --- |
| `GET /api/admin/platform/settings/services` | 返回可选代理、镜像站标识和最近检测结果 |
| `POST /api/admin/platform/settings/network/probe` | 请求包含 `kind` 和 `selection`。业务值为 `git`、`github`、`toolchain`、`docker`、`dependency` 或 `external`，不接收自定义 URL |
| `GET`、`PUT /api/admin/platform/settings/automation` | 读取或保存带修订号的自动化策略。出口字段在 `services` 下，更新前合并其他菜单的生效值 |
| `GET /api/admin/toolchains` | 模板、已启用的自动模板、可用仓库和近期版本锁 |
| `GET /api/admin/toolchains/mirrors` | 当前 Docker 目录标识及部署允许的候选站点 |
| `POST /api/admin/toolchains/mirrors/test`、`PUT /api/admin/toolchains/mirrors` | 使用 `id`、`template`、`platform` 检测或核验后切换。应同时检查返回的阶段结果和 `failure` |
| `POST /api/admin/toolchains/resolve` | 使用 `template`、`platform`、`tools` 匹配。追加 `?refresh=true` 对公共目录强制联网 |
| `GET /api/admin/toolchains/cache`、`POST /api/admin/toolchains/cache/sync` | 读取状态或启动异步同步。返回后按 `syncing` 跟踪进度 |

用以下请求体复现 Go 模板不限版本的预览。替换为具体项目要求时，将 `tools` 改为工具约束列表，例如 `[{"tool":"go","constraint":">=1.22 <1.24","evidence":"go.mod"}]`。

```json
{"template":"go","platform":"linux/amd64","tools":[]}
```

源码入口包括[出口检测](../../server/src/main/java/com/morningtider/spk/platform/component/NetworkRoutes.java)、[租约过滤](../../server/src/main/java/com/morningtider/spk/build/component/WorkerRoutePolicy.java)、[镜像站准入](../../server/src/main/java/com/morningtider/spk/build/toolchain/MirrorCatalog.java)、[OCI 内容核验](../../server/src/main/java/com/morningtider/spk/build/toolchain/RegistryIndex.java)、[缓存有效性](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCache.java)、[后台同步](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCacheSync.java)和 [Worker 镜像准备](../../worker/sspks/sources/sspks_images.py)。

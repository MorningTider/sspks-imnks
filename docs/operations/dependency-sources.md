# 为自动构建设置依赖源和故障切换

[运维首页](README.md) · [自动依赖支持范围](automatic-dependencies.md) · [平台网络出口](network.md)

使用场景是 Worker 在隔离容器启动前读取固定提交的依赖清单，下载文件并核验摘要。工具目录查询编译镜像版本、Docker 拉取镜像、平台导入依赖归档、DSM 安装套件依赖各有独立设置。

## 平台查询工具版本与摘要

「构建环境 → 工具目录」选择模板、架构和版本范围，点「查看匹配来源」。平台只读当前设置与缓存，列出符合条件的预设、缓存时效、镜像版本目录和需要查询的元数据服务。「预览匹配」先显示相同的本地信息，再实际解析。缓存只有在出口、架构、要求和镜像锁通过复核时才参与匹配。过期记录无法复用。强制重新检测失败不会显示为成功。

「配置平台查询出口」打开「依赖源」，选择名称以「平台查询」开头的分组。可用官方源、部署授权的镜像及代理，按顺序配置。未设置时继承工具目录代理。保存后回到工具目录检查实际版本，不必重启。切换元数据源会隔离相关模板的旧缓存，不会改变 Worker 的下载源、已保存的镜像锁或 Docker 引擎配置。

| 分组 | 查询内容 | 触发条件 |
| --- | --- | --- |
| `tool-npm` | npm 兼容的版本和完整性元数据，可选 `tool-npm-cn` | pnpm、Yarn，或限制 npm 版本。仅匹配 Node 镜像时无需此查询 |
| `tool-pypi` | PyPI 的 CMake 发布文件和摘要 | CMake 模板 |
| `tool-packagist` | Composer 版本及 PHP 兼容要求 | Composer 模板 |
| `tool-composer` | 对应版本的 phar 摘要 | Composer 已找到兼容版本 |

部署者可在现有 `SPK_DEPENDENCY_REPOSITORIES` 登记以上分组的 HTTPS 服务，要求 `credential=false`，保留官方接口路径。管理员只能选择已批准标识。选择镜像等同于信任该站提供的版本与校验摘要。只有临时连接、超时、限流或服务暂不可用才尝试下一项。证书、权限、重定向、内容或摘要错误都会阻止本次匹配。平台的元数据出口不下发到 Worker，也不会使用 Worker 私仓凭据。检测仓库根地址只说明连通情况，需结合对应模板的预览核对协议和实际响应。

## Worker 从页面选源

1. 打开「构建环境 → 依赖源」，在「平台查询与 Worker 下载」中选择下载内容。首次升级后所有生态沿用各自官方源，代理继承「系统管理 → 服务连接与代理 → 网络出口」的编译依赖设置。
2. 点击「添加出口」，选择首选源和代理。比如需要经国内镜像下载公开 npm 包，选择 `npm-cn` 和「直连」。如果允许访问官方站，再添加「官方源」，代理选「继承依赖代理」或已登记的代理。通过上移和下移排列顺序。
3. 点击「检测出口」，平台按当前生态的草稿逐条访问已登记的仓库基址。未设置出口时检测官方源和继承代理。检测不会保存草稿、跟随跳转或使用 Worker 的私有凭据。HTTP 401 或 403 说明服务有响应，仍需核对授权。仓库根路径返回 404 时，具体文件可能仍然可用。
4. 检查其他生态，点击「保存全部生态」。每组最多 8 个不同的来源与代理组合。保存后新领取的自动构建使用新顺序，已领取的任务保留本次策略。移除某组的全部出口并保存会恢复该组默认行为。并发编辑冲突时服务器拒绝旧修订，保留页面草稿供核对。
5. 用已确认来源的最小锁文件构建一次，查看「准备并核验工具链」和构建日志。发生切换时，日志中的 `[dependency-retry]` 记录原站、来源代号和代理代号。每次租约内同一种切换只记一次。缓存命中时可能没有下载。检查最终制品和摘要校验结果后再扩大使用范围。

包含私有包名或内部路径时，**仅选择能接收这些信息的来源**，同时核对元数据源、文件源和独立校验源。显式顺序只访问已选项。把官方或公共镜像列为备用会在切换时向相应站点发送坐标。策略作用于整个平台，若不同项目需要隔离仓库权限，请采用项目专用离线归档。

## 预取与断网安装

- [BuildKit 的 Python 工具声明](../projects/configuration.md#在-buildkit-执行前准备-python-工具)需要支持该能力的 Worker。HTTP 领取时上报 `pythonWheels=true`，本地交换目录写入 `python-wheels`。声明只允许已锁定项目修订的 BuildKit 脚本使用，回放不允许联网补齐。
- 在依赖源中分别核对 `pypi` 元数据和 `python` 文件出口。前者需要版本 JSON，只有 Simple API 的站点不能提供。首次准备必须能访问对应索引和文件。已授权的备用源依次尝试，临时断流和缺文件可以切换。证书、授权、摘要和来源策略校验失败时停止。临时故障按资源策略只重试出错文件，各次请求共用步骤截止时间。
- 公开 wheel 清单按项目、来源、出口、目标和版本约束隔离，最多复用一小时，受缓存配置限制。命中后逐文件复核 SHA-256。使用凭证的源须重新核验，缓存不会赋予访问权限。只读挂载就绪后用 `--no-index` 安装，容器内无需访问索引。缓存失效且所有授权源都不可达时，本次依赖准备失败。
- 若 pip 在旧脚本中提示没有符合要求的版本，先查此前的连接记录和索引响应，再查解释器、架构和版本。仅凭 `from versions: none` 无法判断网络是否中断，调度器不会因此重放整段脚本。

## 如何看实际下载记录

在「构建环境 → 依赖源」切换语言生态，可以看到各来源与实际代理最近一次上报的结果。平台和 Worker 可能使用不同的网络。判断故障切换是否生效时，先对照上报时间、成功次数、瞬时故障和传输速度，再核对同一构建日志里的 `[dependency-retry]`。冷却状态只描述该次构建结束时的情况。

平台在构建成功或失败时接收 `claimed` 阶段的 `[dependency-summary]`。同一任务和尝试仅保存一次，最多保留最近 50 次有统计的报告。清理相应构建日志会同步删除统计。旧版 Worker、全部命中缓存、上报缺失或摘要被截断时可能没有数据。页面检测不会写入实际下载记录。

## 来源协议

内置可选项来自[部署目录](../../worker/sspks/config/dependency-sources.json)。国内镜像用于相应的标准路径，站点的可达性、授权和文件覆盖范围由运行 Worker 所在网络决定。

| 生态标识 | 用途与映射规则 | 内置可选镜像 |
| --- | --- | --- |
| `npm` | npm、pnpm 和 Yarn 依赖及所需 npm 元数据。标准 `/包名/-/文件名.tgz` 路径 | `npm-cn` |
| `python` | Python、pip、CMake 依赖的 wheel 文件 | `pypi-files-cn` |
| `pypi` | PyPI JSON 元数据。只支持 Simple API 的站点不能用于此项 | 可登记 |
| `maven` | Maven 与 Gradle 主仓库。用所选基址替换含 `/maven2` 的官方前缀 | `maven-cn` |
| `maven-check` | 未提供文件摘要时，按原解析规则进行第二次独立核验。与主源的所有主机均需不同 | 可登记 |
| `go` | Go 模块代理，保留模块路径和版本，仍复算 `go.sum` | `go-cn` |
| `cargo` | Cargo 按锁文件固定的 crates.io 制品路径 | 可登记 |
| `nuget` | NuGet V3 元数据及固定包路径 | 可登记 |
| `composer` | Composer 发行工具 | 可登记 |
| `github-tree`、`github-zip` | GitHub 提交树与锁定的 ZIP，分开选择 API 与文件源 | 可登记 |

镜像、私有仓库需实现对应协议并提供相同的相对路径和元数据格式。除 Maven 前缀替换外，文件路径附加到基址下。Worker 按既有[锁文件规则](automatic-dependencies.md#支持范围)解析。npm 和 Yarn 的锁文件还可引用选定仓库的 HTTPS 基址，此时所有出口必须使用同一基址，可用不同代理。其他格式使用原支持的规范坐标。遇到自定义地址、特殊锁格式或依赖登录重定向的站点时，请使用已校验的离线归档。

### 私有 PyPI 与 NuGet 返回仓库内的链接

Worker 只接受当前任务在对应生态选中的 HTTPS 基址，包含精确的端口和路径前缀。多个前缀同时匹配时采用最具体的一项。私有链接固定到该基址，允许更换同一基址下的代理。即使配置了其他备用仓库，也不会把私有链接中的路径发送给那些站点。仓库返回官方规范链接时，仍按任务选定的出口顺序下载，不会自动加入官方源。

- **Python** 需要分别设置 `pypi` 元数据和 `python` 文件源。假设两者都由 `https://packages.example.org/repo/python` 提供，应分别登记两个不同的来源标识并在对应生态选用。元数据路径为 `/pypi/<包名>/<版本>/json`，其中的 wheel 链接应指向选中的文件基址下的标准 `/packages/` 路径。平台保留包名、版本、ABI、架构和 SHA-256 检查。仅登记元数据源不能授权下载该站点上的文件。`uv.lock` 仍需使用受支持的 PyPI 索引声明。
- **NuGet** 通过 `nuget` 一组出口读取 V3 注册记录、目录记录和包文件。`catalogEntry` 和 `packageContent` 可使用选中基址下的规范路径，不能分别指向两个不同的私有基址。目录的 `@id` 必须与 `catalogEntry` 完全一致。Worker 继续核对包名、版本、文件大小和 SHA-512，SDK 核对锁文件中的内容摘要。

## 新增部署授权

日常切换来源或代理直接在页面保存。首次允许访问另一个私有仓库、增加新的国内站点或新增代理时，平台和 Worker 都要有相应部署授权。下面的域名仅作示例。保留已有授权，避免覆盖其他项目仍使用的配置。

```sh
export SPK_DEPENDENCY_REPOSITORIES='[{"id":"team-npm","ecosystem":"npm","kind":"PRIVATE","base":"https://packages.example.org/repository/npm","credential":true},{"id":"go-regional","ecosystem":"go","kind":"DOMESTIC","base":"https://modules.example.org","credential":false}]'
export SPK_APPROVED_PROXIES=office=http://proxy.example.org:3128
export SPK_DEPENDENCY_AUTH_DIRECTORY=/var/lib/sspks-build-worker/repository-auth
```

- `SPK_DEPENDENCY_REPOSITORIES` 是允许追加的仓库 JSON 数组，最多 128 项。两端使用完全相同的字符串。`id` 为 1 至 64 位英文字母、数字、下划线或连字符，在整个目录内唯一。`ecosystem` 取上表标识。`kind` 为 `DOMESTIC` 或 `PRIVATE`。`base` 使用小写 HTTPS 主机名，可带明确端口和路径前缀，末尾无斜杠。不允许账号、密码、查询参数或片段。`credential` 必须为布尔值，只有私有仓库可选 `true`。
- `SPK_APPROVED_PROXIES` 沿用[网络出口登记规则](network.md#一分别配置六类出口)。选择「继承依赖代理」时优先使用当前租约中经批准的编译依赖代理或直连策略，未选择时沿用 Worker 的 `SPK_TOOLCHAIN_HTTPS_PROXY`。
- `SPK_DEPENDENCY_AUTH_DIRECTORY` 仅在需认证的 Worker 上设置。用 Worker 账号创建绝对路径、私有权限 `0700` 的目录，每个仓库放一个 `<id>.json`，如 `team-npm.json`。使用仅 Worker 账号可读写的普通文件，建议 `0600`。禁止符号链接和多重硬链接。内容只有 `base` 和 `authorization` 两个字符串。前者需与登记的完整基址一致，后者由部署密钥管理工具写入相应 Bearer 或 Basic 请求头值。凭据保持只读下载权限。不要放入配方、Git、页面或服务日志。

Mac 单机模式在安装账号的 `~/Library/Application Support/SSPKS Platform/config.env` 使用上述 `export` 语法，认证目录改为 Worker 拥有、路径无符号链接的实际位置。systemd 模式在 `/etc/sspks-platform.env` 和 `/etc/sspks-worker.env` 登记相同目录和代理授权，省去 `export`。只在运行本地执行器时才给平台进程配置认证目录。Compose 平台通过 [compose.yaml](../../compose.yaml) 读取前两个变量，外部 Worker 仍需单独配置。受管实例池由管理进程继承部署变量。

更换授权前应排空任务并备份环境配置。更新两端服务环境并重启相应进程，确认 Worker 心跳正常。已有显式策略时，增删部署授权或改变目录内容后要回到「依赖源」复核并重新保存，防止同名标识静默指向新站点。认证文件可在同一基址下按原权限原子替换，不向平台上传。若需撤销私有源，请先把涉及私有包的项目切换到可用的可信出口或离线归档，再移除授权。

## 领取与故障处理

```mermaid
sequenceDiagram
    participant Admin as 管理页面
    participant Platform as 平台
    participant Worker as Worker
    participant Source as 依赖仓库
    Admin->>Platform: 保存修订、目录摘要和有序来源标识
    Platform->>Platform: 校验部署授权、代理、主源与独立源，原子递增修订
    Worker->>Platform: 领取并声明本地目录摘要
    Platform->>Platform: 在领取事务筛选兼容任务
    Platform-->>Worker: 本次租约中的策略快照
    Worker->>Worker: 校验目录，解析本机代理与授权
    loop 优先使用已过冷却期的出口，成功或不可重试错误即停止
        Worker->>Source: HTTPS 请求固定路径
        Source-->>Worker: 元数据、制品或错误
    end
    Worker->>Worker: 检查摘要和归档，写入隔离缓存并只读挂载
```

- 管理接口为 `GET/PUT /api/admin/platform/settings/dependency-sources`。`PUT` 需要管理员身份与 CSRF 令牌。策略保存在 `spk_dependency_sources`。页面提交原修订号、目录摘要和各组标识。无效组合返回 400，修订或授权冲突返回 409。
- 平台和 Worker 对内置目录原始字节、单个零字节、去除首尾空白后的额外目录 UTF-8 字节依次计算 SHA-256。HTTP Worker 通过 `dependencySourcesSha256` 声明摘要，本地执行器读取 `dependency-sources` 标记文件。当启用显式策略时，缺少匹配摘要的 Worker 跳过需要自动下载的任务，仍可领取兼容的纯打包、固定预设和其他任务。未设置覆盖时兼容旧租约。存在覆盖时，只有外层租约的 `dependencySources` 能改变来源，脚本不能插入目标地址。
- 连接中断、超时、文件不存在、限流和临时服务错误可切换到下一项。发生 HTTP 404 时仅针对显式策略切换。未下载完整的内容丢弃。禁止重定向，TLS 证书错误、认证失败、文件过大、摘要不符或非法锁文件立即终止。各出口单独构造请求头，私有授权不转发。策略变更后复用缓存的范围随修订调整，命中仍核对摘要。

### 如何判断故障源是否恢复

同一租约内，Worker 按依赖生态、来源标识和实际代理分别记录故障。继承代理与手动选择解析到同一出口时，每个文件只尝试这个组合一次。连接中断、响应不完整、超时、限流或临时服务错误使该组合降至其他可用出口之后。首次冷却 30 秒，连续故障依次延长为 60、120、240、300 秒，最长 300 秒。

冷却结束后，下一次真实下载会按配置顺序重新尝试该出口，不会额外发送探测请求。若其他可用出口都无法提供文件，仍按冷却到期时间从早到晚尝试剩余的授权出口。成功后恢复原顺序。HTTP 404 表示当前文件不存在，清除该出口的连续连接故障，继续查找该文件。后续文件仍可使用该出口。新租约重新开始统计，其他任务与其他生态不受影响。

任务结束时按实际尝试的组合汇总请求次数、成功次数、瞬时故障次数、成功传输的字节数、累计请求耗时和结束时是否仍在冷却。缓存命中不增加请求次数。HTTP 404、认证和证书错误仅计入尝试数。下载成功与后续文件校验分开统计，判断制品是否可用仍以摘要检查和构建结果为准。摘要只包含生态对应的官方主机和来源、代理标识，不记录私有 URL、请求路径或授权头。

- 回归入口为 `cd server && mvn -Dtest=DependencySourcesApiTest test`、`cd worker && python3 -B -m unittest tests.test_dependency_routes tests.test_auto_dependencies` 和 `cd web && node --test tests/dependencySources.test.mjs`。这些测试使用模拟仓库，不依赖生产凭据。

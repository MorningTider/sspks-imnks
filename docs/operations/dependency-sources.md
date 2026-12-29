# 为自动构建设置依赖源和故障切换

[运维首页](README.md) · [自动依赖支持范围](automatic-dependencies.md) · [平台网络出口](network.md)

使用场景是 Worker 在隔离容器启动前读取固定提交的依赖清单，下载文件并核验摘要。工具目录查询编译镜像版本、Docker 拉取镜像、平台导入依赖归档、DSM 安装套件依赖各有独立设置。

## 从页面选源

1. 打开「构建环境 → 依赖源」，选择「语言生态与下载内容」。首次升级后所有生态沿用各自官方源，代理继承「系统管理 → 服务连接与代理 → 网络出口」的编译依赖设置。
2. 点击「添加出口」，选择首选源和代理。比如需要经国内镜像下载公开 npm 包，选择 `npm-cn` 和「直连」。如果允许访问官方站，再添加「官方源」，代理选「继承依赖代理」或已登记的代理。通过上移和下移排列顺序。
3. 检查其他生态，点击「保存全部生态」。每组最多 8 个不同的来源与代理组合。保存后新领取的自动构建使用新顺序，已领取的任务保留本次策略。移除某组的全部出口并保存会恢复该组默认行为。并发编辑冲突时服务器拒绝旧修订，保留页面草稿供核对。
4. 用已确认来源的最小锁文件构建一次，查看「准备并核验工具链」和构建日志。发生切换时，日志中的 `[dependency-retry]` 记录原站、来源代号和代理代号。每次租约内同一种切换只记一次。缓存命中时可能没有下载。检查最终制品和摘要校验结果后再扩大使用范围。

包含私有包名或内部路径时，**仅选择能接收这些信息的来源**，同时核对元数据源、文件源和独立校验源。显式顺序只访问已选项。把官方或公共镜像列为备用会在切换时向相应站点发送坐标。策略作用于整个平台，若不同项目需要隔离仓库权限，请采用项目专用离线归档。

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
    loop 按已选顺序，成功或不可重试错误即停止
        Worker->>Source: HTTPS 请求固定路径
        Source-->>Worker: 元数据、制品或错误
    end
    Worker->>Worker: 检查摘要和归档，写入隔离缓存并只读挂载
```

- 管理接口为 `GET/PUT /api/admin/platform/settings/dependency-sources`。`PUT` 需要管理员身份与 CSRF 令牌。策略保存在 `spk_dependency_sources`。页面提交原修订号、目录摘要和各组标识。无效组合返回 400，修订或授权冲突返回 409。
- 平台和 Worker 对内置目录原始字节、单个零字节、去除首尾空白后的额外目录 UTF-8 字节依次计算 SHA-256。HTTP Worker 通过 `dependencySourcesSha256` 声明摘要，本地执行器读取 `dependency-sources` 标记文件。当启用显式策略时，缺少匹配摘要的 Worker 跳过需要自动下载的任务，仍可领取兼容的纯打包、固定预设和其他任务。未设置覆盖时兼容旧租约。存在覆盖时，只有外层租约的 `dependencySources` 能改变来源，脚本不能插入目标地址。
- 连接中断、超时、文件不存在、限流和临时服务错误可切换到下一项。发生 HTTP 404 时仅针对显式策略切换。未下载完整的内容丢弃。禁止重定向，TLS 证书错误、认证失败、文件过大、摘要不符或非法锁文件立即终止。各出口单独构造请求头，私有授权不转发。策略变更后复用缓存的范围随修订调整，命中仍核对摘要。
- 回归入口为 `cd server && mvn -Dtest=DependencySourcesApiTest test`、`cd worker && python3 -B -m unittest tests.test_dependency_routes tests.test_auto_dependencies` 和 `cd web && node --test tests/dependencySources.test.mjs`。这些测试使用模拟仓库，不依赖生产凭据。

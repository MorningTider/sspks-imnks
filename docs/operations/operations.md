# 部署与运维

[文档导航](../README.md) · [部署与运维](README.md) · [本机试用](../getting-started/quickstart.md) · [Worker](worker.md) · [排障](troubleshooting.md)

| 场景 | 使用的文件 | 交付内容 |
| --- | --- | --- |
| 首次部署单个服务 | [compose.yaml](../../compose.yaml) | 镜像内含前端和 API，运行数据放在卷中 |
| Linux 主机托管 | [systemd 单元](../../deploy/systemd/sspks-platform.service)和[打包脚本](../../deploy/systemd/package-systemd.sh) | 从 Git 当前提交生成 JAR、网页、Worker 和部署文件 |
| 升级现有 macOS 实例 | [暂存脚本](../../deploy/macos/stage-macos.sh)和[升级脚本](../../deploy/macos/upgrade-macos.sh) | 从本地构建结果和当前工作区收集同一批文件，沿用原安装配置 |

## 统一部署入口

在仓库根目录运行 [deploy/deploy.sh](../../deploy/deploy.sh)。脚本目录和回切说明见[部署入口](../../deploy/README.md)。先确认目标和操作范围，再执行。以下三条只打印计划，适合在开发机上对照不同环境。

```sh
bash deploy/deploy.sh macos --dry-run
bash deploy/deploy.sh systemd --dry-run
bash deploy/deploy.sh compose --dry-run
```

| 目的 | 命令选项 | 看什么 |
| --- | --- | --- |
| 验证本机升级条件 | `--check` | 已有实例、运行环境和必要工具。Compose 检查配置和 Docker 引擎 |
| 验证打包条件 | `--package 新目录 --check` | 检查构建环境和输出目录，无需目标主机安装路径 |
| 只交付文件 | `--package 新目录` | macOS 的可升级目录、systemd 的压缩包或 Compose 的镜像与校验文件 |
| 切换本机服务 | 省略上述选项 | 在目标主机执行。升级前先备份数据和密钥、排空任务，并确认用户和安装目录 |

macOS 默认构建当前工作区，systemd 默认读取 Git 的 HEAD。两者均可加 `--skip-build` 使用工作区已有的 `server/target`、`web/dist` 和 Worker 文件。使用前确认产物来自同一修订，避免旧的 JAR 和新页面混用。Compose 通过 Dockerfile 构建平台服务，执行构建还需要单独[配置 Worker](worker.md)。

## 先确定地址和数据目录

1. **对外地址**　`SPK_PUBLIC_BASE_URL` 填 NAS 可访问的站点地址，如 `https://spk.example`。平台用它生成下载和图标链接。请勿填工作台的 `/#admin` 或重复附加 `/repository`。地址为空时，正式 DSM 接口返回空目录。
2. **反向代理**　[统一 HTTPS 配置](../../deploy/nginx/nginx-platform-https.conf)将浏览器请求转给首页，将 DSM 表单和带设备参数的查询转给 `/repository`。替换域名、证书路径和上游端口。直接使用后端时，DSM 套件源填写 `/repository` 的完整地址。
3. **账号和密钥**　空库用 `openssl rand -hex 32` 生成 `SPK_ADMIN_SETUP_TOKEN`，[注册首个管理员](../getting-started/quickstart.md)。若已用 `ADMIN_PASSWORD` 初始化账号，请用现有账号登录。Git、模型、目录等加密密钥要单独备份，保管方式见[管理与集成](../platform/administration.md)。
4. **持久化**　让平台账号能写入 SQLite 所在目录和 `SPK_STORAGE`。依赖缓存、镜像归档若另设路径，也要记录卷映射和访问权限。只保存数据库无法恢复 SPK。

保存 NAS 的 SSH 凭证前，请单独设置 64 个十六进制字符的 [`SPK_DEVICE_MASTER_KEY`](../verification/device-connection.md#部署前准备)，与数据库备份分开保管。也可以仅部署[只读 Agent](../verification/device-agent.md) 并核对 HTTPS 反向代理。按网络选择下载入口需显式开启[内外网分流](../platform/download-routing.md)。上线前请核对[来源策略](../platform/source-policy.md)，并按[平台备份与恢复](platform-backup.md)进行恢复演练。

启用[套件签名](../platform/artifact-signing.md)前，给平台和备份任务配置同一份独立的 `SPK_SIGNING_MASTER_KEY`，确认平台的 Java 运行目录包含 `keytool`。仅配置密钥不会启用签名。管理员确认启用后，历史未签名包会立即停止供源，需核实来源和摘要后补签，或重新构建。

## Docker Compose 部署

在仓库根目录准备权限为 `0600` 的 `.env`。将下面两项改为实际值。初始化令牌是随机生成的 64 位小写十六进制字符串。

```ini
SPK_PUBLIC_BASE_URL=https://spk.example
SPK_ADMIN_SETUP_TOKEN=<首次注册令牌>
```

```sh
bash deploy/deploy.sh compose --check
bash deploy/deploy.sh compose
docker compose ps
curl -fsS http://127.0.0.1:8090/api/health
```

默认映射到 `127.0.0.1:8090`。容器内 `/app/data` 挂载 `platform-data`，默认项目名为 `platform`。已有实例须沿用原项目名和环境文件，改用新项目名会创建另一份卷。需要独立构建时，另行[注册 Worker](worker.md)。

升级前保留旧镜像。冷备份时停止写入并停掉平台服务，备份数据卷和配置。恢复演练使用独立空卷和原镜像，核对账号、发布记录、目录和文件摘要后再切换。

## Java 21 与 systemd 部署

1. 在仓库根目录执行 `bash deploy/deploy.sh systemd --package /path/to/new-directory`。构建机需要 JDK 21、Maven、Node.js、npm、Python 3、tar 和 shasum。脚本通过 `git archive` 读取 HEAD，执行后端测试、前端构建和升级验收文件检查，生成 `sspks-systemd-<提交前缀>.tar.gz`。
2. 核对发布包来源和 `SHA256SUMS`。在目标 Linux 创建专用账号 `sspks-platform`，安装 Java 21。将 `platform.jar` 放入 `/opt/sspks-platform/`，将 `web.tar.gz` 展开到该目录的 `web/`，确认 `web/index.html` 存在。
3. 安装 [sspks-platform.service](../../deploy/systemd/sspks-platform.service)，准备下方环境文件和数据目录。执行 `sudo systemctl daemon-reload` 和 `sudo systemctl enable --now sspks-platform.service`。服务使用回环地址 8090。按上面的说明配置 HTTPS。
4. 需要构建时，另行安装发布包中的脚本、Python 模块、图标以及 [Worker 单元和定时器](worker.md)。执行端依赖和平台 JAR 分开安装。

### SQLite 配置示例

`/etc/sspks-platform.env` 仅允许受信部署账号读取。启动前创建 `/var/lib/sspks-platform/data` 并将其交给服务账号。`SPK_TARGET_DSM` 描述部署目标，实际目录仍按请求中的固件和机型计算。

```ini
SPK_PUBLIC_BASE_URL=https://spk.example
SPK_TARGET_DSM=7.4-90080
DATABASE_URL=jdbc:sqlite:/var/lib/sspks-platform/data/platform.db
SPK_STORAGE=/var/lib/sspks-platform/data/artifacts
SPK_ADMIN_SETUP_TOKEN=<随机注册令牌>
```

SQLite 默认启用 WAL，连接池上限为 4，可用 `SPK_DB_POOL_SIZE` 调整。读查询可与写事务并发，多个写事务仍排队，锁等待上限为 5 秒。数据库需放在运行平台的本地文件系统。使用 `jdbc:sqlite::memory:` 的独立内存库时，请将连接池上限设为 1。

### 已有 systemd 实例升级

1. 暂停写入并等待 Worker 空闲。备份 SQLite、套件目录、当前程序、配置和密钥。运行中的 SQLite 应使用在线备份接口获取一致副本，不能只复制正在写入的主数据库文件。
2. 在目标主机用管理员权限运行随发布包交付的 [upgrade-systemd.sh](../../deploy/systemd/upgrade-systemd.sh)，如 `bash upgrade-systemd.sh /path/to/release.tar.gz`。脚本校验产物，替换程序并检查健康接口、前端入口和主脚本摘要。
3. 复核 `/opt/sspks-platform/revision`、原定时器状态和实际 Worker 心跳。切换失败时脚本尝试恢复旧程序。数据恢复需要使用升级前的一致备份，先在隔离目录验证旧程序能读取数据。
4. Nginx 站点和已有 systemd 单元由部署者管理。日志没有进入 journal 时，按[执行端日志配置](worker.md#升级已有-worker-的日志配置)核对。

## 升级已安装的 macOS 实例

以下命令用于已有 LaunchDaemon、虚拟环境和服务目录的主机。首次部署请选用上方的 Compose 或 Linux 方案。

```sh
bash deploy/deploy.sh macos --package /path/to/new-directory --check
bash deploy/deploy.sh macos --package /path/to/new-directory
```

暂存目标目录必须尚未创建。`revision` 记录基线提交，`SHA256SUMS` 对应实际交付内容。工作区如有未提交更改，请先核对其是否属于本次升级。

将完整目录传到目标 Mac 的同一文件系统，默认安装可用原安装账号双击解压目录内的 `Upgrade.command`。它会核对文件并调用同一升级脚本。需要先单独预检时，在交付目录内执行 `CHECK_ONLY=1 bash upgrade-macos.sh .`。确认预检通过后执行 `bash upgrade-macos.sh .`。脚本使用现有的 LaunchDaemon、虚拟环境及配置，仅对服务启停使用 sudo。默认安装位置为 `~/Library/Application Support/SSPKS Platform`，默认回环端口 18090。非默认实例使用 `SSPKS_HOME` 和 `SSPKS_PORT`。

切换前和停服期间复查活动任务。脚本移动旧版 runtime 与 web 并保留路径，启动后核对健康状态、首页和主脚本。检查失败会尝试恢复同批旧程序。数据库、配置、制品留在原目录。成功后在「构建配置 → Worker 与队列」核对 Worker 心跳和能力，在运行监控核对队列与告警。恢复到较早程序前，核对旧版本是否识别当前发布保护和数据库结构。

### MacBook 的可选只读套件源

[macos-dsm-source.conf](../../deploy/macos/macos-dsm-source.conf) 供单独的 macOS Apache 进程使用，平台升级时不会自动启用。它只转发套件目录和已发布的 SPK、图标，重写下载链接并限制客户端 IP。使用明文 HTTP，限回环测试或经所有者同意的可信局域网。不得配置公网端口转发。管理台继续使用独立的 HTTPS 地址。

在 MacBook 上从仓库根目录进行回环测试，先将 `PLATFORM_ORIGIN` 指向当前套件目录中下载链接的源地址，去掉末尾的斜杠。按 Ctrl+C 结束测试。

```sh
export SOURCE_ROOT="$(mktemp -d)"
mkdir "$SOURCE_ROOT/empty"
export SOURCE_ADDRESS=127.0.0.1 SOURCE_CLIENT=127.0.0.1 SOURCE_PORT=18996
export PLATFORM_PORT=18090
export PLATFORM_ORIGIN="${PLATFORM_ORIGIN:?请填写当前下载链接的协议与主机地址}"
/usr/sbin/httpd -t -f "$PWD/deploy/macos/macos-dsm-source.conf" && \
    /usr/sbin/httpd -DFOREGROUND -f "$PWD/deploy/macos/macos-dsm-source.conf"
```

如明确选用局域网模式，将 `SOURCE_ADDRESS` 固定为 MacBook 的局域网 IPv4，将 `SOURCE_CLIENT` 固定为 NAS 的单个局域网 IPv4，并确保两个地址都有固定租约。使用 `http://<MacBook 局域网 IPv4>:<SOURCE_PORT>/`。复核非指定客户端被拒绝、目录返回的域名和端口正确、管理路径不可访问、整包摘要和断点续传通过。访问记录在 `SOURCE_ROOT/source-access.log`，仅含时间、客户端、方法、状态、字节数和请求耗时。

## 升级后的检查

- 访问 `/api/health`，再打开网页目录和 `/#admin`。重启会使原会话失效，请重新登录。
- 核对「运行监控」和「调度任务」。确认执行端在线、节点能力符合配方、下一次触发时刻符合时区。
- 平台升级不会改写 NAS Agent。对一键配置的设备，在「群晖服务器」详情中[检查版本，按需升级采集脚本](../verification/device-agent.md#更新监控采集脚本)，核对新快照。
- 从 NAS 路径核对[目录、下载和续传](../platform/publishing.md#验证目录和下载)。使用第三方聚合时重新预览，内存中的备用目录不会随重启保留。
- 旧地址需要继续提供下载时，可参考 [Nginx 子路径配置](../../deploy/nginx/nginx-public-source.conf)。等新地址实际可达后再切换对外链接。

## 批量初始化上游检测

批量部署时可以执行 `bash deploy/deploy.sh macos --package /path/to/new-directory --monitors /path/to/monitors.json`，随包提供一次性检测清单。清单是最多 50 项、64 KiB 以内的数组，元素字段与 `POST /api/admin/upstream/projects/monitor` 相同。默认部署不附带清单。程序启动后只读取 JAR 旁的 `initial-monitors.json`，用工作台的检测服务逐项创建任务，跳过已有仓库，处理成功后重命名为 `initial-monitors.applied.json`。如某项配置无效，检查已导入的项目并修正清单后重启。首次网络检测失败会保留日历任务，等待下次检查。清单不接受构建步骤、发布或清理策略。

## 导入旧站 SQLite 套件索引

在部署机用 Python 3.9 或更高版本在解压的部署包目录中运行 `python3 import-legacy.py /var/www/spk`，先检查旧索引引用的文件、大小、MD5 和 SPK 元数据。先对旧站的一致备份执行检查，再用同一备份追加 `--apply` 并输入新平台管理员密码。导入会重新检查所有文件，全部通过后才登录并上传。默认访问本机 8090，可用 `--port` 指定实际端口。

导入走平台的上传、校验和去重流程，新记录保存为草稿。同一文件重复导入会返回已有记录。逐项核对结果后，可在管理端选择发布。

旧 PHP 站迁移验收通过后，可在原监听地址的 Nginx server 块使用 [旧站代理配置](../../deploy/nginx/nginx-legacy-source.conf)。原根路径及 `/index.php` 的 DSM 查询转至新版目录，浏览器仍通过根路径打开公开目录。部署前在独立监听端口核对原地址格式、完整下载和分段下载，再切换正式监听配置。回退时恢复已备份的旧 server 块。

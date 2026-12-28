# 工作台部署

仓库统一入口为 `deploy/deploy.sh`。在目标主机执行默认动作会更新服务。只生成文件时指定 `--package`，它不会连接远端主机或切换服务。

| 目标 | 默认动作 | `--package 新目录` |
| --- | --- | --- |
| `macos` | 构建当前工作区并升级已有的 LaunchDaemon 安装 | 可直接传到目标 Mac 的完整目录 |
| `systemd` | 从 Git HEAD 构建并升级已有的 `/opt/sspks-platform` | 包含运行文件、升级脚本和模板的 tar.gz |
| `compose` | 构建并启动或更新 Compose 中的 platform 服务 | 本地镜像 `platform.tar`、标签文件 `image` 和摘要清单 |

## 先检查，再部署

`--dry-run` 只输出计划，可跨平台查看。`--check` 检查当前目标、工具和所选输入，既不执行构建也不停服。两者任选一个，都能与 `--package` 组合。输出路径的上级目录必须可写，目标目录必须尚未创建。仓库以外的相对路径按调用者当前目录解析。

```sh
deploy/deploy.sh macos --dry-run
deploy/deploy.sh macos --check
deploy/deploy.sh macos
```

原生打包需要 Git、Bash、Python 3、tar、shasum、Maven 配合 JDK 21 以及 Node.js 和 npm。建议使用 Python 3.12 和 Node.js 22。默认执行后端构建测试与前端生产构建。已有同一批工作区产物时可加 `--skip-build`，复用 `server/target` 中唯一的工作台 JAR 与 `web/dist`。此时 Linux 也收集当前工作区，归档名附带 `-worktree`。打包前核对 JAR 中的 Agent 和验收配置、前端目录及 Worker 运行清单。修订号记录基线提交，SHA-256 清单标识实际内容。

### macOS 本机升级或分发

默认安装位置是 `~/Library/Application Support/SSPKS Platform`，回环端口为 18090。可用 `SSPKS_HOME`、`SSPKS_PORT` 指定已有安装。请以原安装账号执行，仅在系统提示时为服务启停提供 sudo 验证。已有受管池要重新配置启动片段、核对新心跳时，设置 `SSPKS_POOL_NAME` 为已初始化的池目录名。省略该变量保留原启动配置。可选的 `--monitors 文件` 只接收[公开上游检测清单](../docs/operations/operations.md#批量初始化上游检测)，不附带账号凭据。

```sh
deploy/deploy.sh macos --package /tmp/sspks-macos --skip-build --check
deploy/deploy.sh macos --package /tmp/sspks-macos --skip-build
```

将完整目录传到目标 Mac 的安装卷。在目标机核对可信来源与摘要后，双击包内 `Upgrade.command`，或在包内按以下顺序操作。升级会移动包内的 runtime 和 web，若需多机部署请保留原始副本。

```sh
CHECK_ONLY=1 bash upgrade-macos.sh .
bash upgrade-macos.sh .
```

升级锁防止同时切换。服务停止前后复查活动任务、队列和验收租约。新版本通过健康、首页和静态资源检查后启动 Worker，成功时保留 `rollback.*`。启动失败则恢复旧程序和本次替换的启动脚本。若进程无法停止或文件恢复不完整，保留现场并报告所在目录。

### Linux systemd

```sh
deploy/deploy.sh systemd --check
deploy/deploy.sh systemd
```

请在安装了 systemd 服务和 Worker 定时器的 Linux 主机上执行。构建用普通账号，切换时需要 sudo 或 root。默认回环端口 8090，非默认端口设置 `SERVER_PORT`。跨机打包可执行 `deploy/deploy.sh systemd --package /tmp/sspks-linux`。将归档传到目标机后，按[部署与运维](../docs/operations/operations.md)执行包内 `upgrade-systemd.sh`，参数为原始归档的路径。切换持有独占锁，备份并核对旧 JAR，等待 Worker 完成任务。失败时回滚程序、Web 和 Worker 文件，完整恢复后再启动定时器。安装目录下的 `release.*` 保留回滚材料。

### Compose

先依照[本机试用](../docs/getting-started/quickstart.md)设置公开地址和初始化配置。需要可用的 Docker 引擎及支持 `up --wait-timeout` 的 Compose。服务继续使用仓库根目录的 [compose.yaml](../compose.yaml) 及既有项目名。

```sh
deploy/deploy.sh compose --check
deploy/deploy.sh compose
```

更新前为原容器镜像保留本地回滚标签。等待健康检查最多 180 秒，失败时以原镜像和当前 Compose 配置重建。首次部署失败只停止该服务，保留容器与卷供排查。仅分发镜像时用 `--package`，在接收端校验 `shasum -a 256 -c SHA256SUMS` 后执行 `docker image load -i platform.tar`，加载不会自动启动服务。

**回滚范围**　三种方式均回退应用版本。数据库、持久化制品、密钥和外部系统数据独立管理。升级前请完成一致性备份并确认旧版兼容性，详见[运维文档](../docs/operations/README.md)。部署脚本不会清空数据卷、覆盖用户环境文件或重新签发账户凭据。

## 维护目录

| 目录 | 内容 |
| --- | --- |
| `common/` | 原生发行输入校验与 Worker 文件清单 |
| `macos/` | Mac 暂存、LaunchDaemon 升级、发行包双击入口和 DSM 源示例 |
| `systemd/` | Linux 打包、升级、服务单元和定时器 |
| `compose/` | Dockerfile、镜像导出和容器更新 |
| `nginx/` | 网关、下载和双向 TLS 模板 |
| `tools/` | 备份、恢复、迁移、设备 Agent 与独立验证工具 |
| `tests/` | 离线协议验证、打包检查及故障注入 |

```sh
python3 -B -m unittest discover -s deploy
python3 -B -m unittest discover -s deploy -p 'test_worker*.py'
node --test deploy/tests/test_verify_dsm_menu.mjs
```

完整测试需要可用的 JAR、回环端口、sqlite3 和 Playwright 浏览器。设置 `SSPKS_BACKUP_TEST_SPRING` 为同版本 spring-test JAR 路径可额外执行 MVC 备份演练。外部安装的 Playwright 可通过 `SSPKS_MENU_PLAYWRIGHT_MODULE` 和 `SSPKS_MENU_BROWSER` 定位。

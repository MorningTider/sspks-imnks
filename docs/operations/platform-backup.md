# 平台备份与隔离恢复演练

[手册首页](../README.md) · [部署与运维](README.md)

备份工具位于 `deploy/tools/sspks_backup.py`。使用 Python 3.9 及以上、支持 JSON 的 SQLite、Java 21 和本次发行包中的平台 JAR。命令在运维主机本地执行，无远程管理接口。先在备份目标之外另存这一版可信 JAR、部署文件和各模块主密钥。

## 备份范围

- SQLite 在线备份 API 读取已提交的 WAL 内容。完整数据库包含账号哈希、平台策略、项目、工作流及修订、设备配置和凭证密文。
- 按数据库记录读取所有仍保有文件的 SPK，并复制组包修订固定的依赖归档。已经永久清理的记录保留在库中。正在删除的制品、缺失文件和摘要不匹配都会阻止新副本生效。
- 清单记录备份格式、平台 JAR 摘要、文件大小、SHA-256 和数量。备用机器须保留同一份 JAR。另行保存命令输出的清单摘要，演练时可用它核对备份。
- 公开地址、上游调度和部分运行参数采用环境变量白名单写入 settings.json。外部环境文件、主密钥、外部数据库、NAS 应用数据、镜像缓存和临时构建目录需单独管理。备份整体包含内部配置和账户信息，存放在受保护的加密卷并限制目录权限。
- 密文使用平台自身的解密实现核对。按数据库实际用到的模块从受限环境载入 SPK_AI_MASTER_KEY、SPK_GIT_CREDENTIAL_MASTER_KEY、SPK_WEBHOOK_MASTER_KEY、SPK_DEPENDENCY_MASTER_KEY、SPK_EXTERNAL_SOURCE_MASTER_KEY 和 SPK_DEVICE_MASTER_KEY。镜像源沿用平台已有的 Git 主密钥回退设置。

## 套件签名和恢复

启用平台独立签名后，备份会保存签名策略、X.509 证书、活动证书的私钥密文和历次制品签名。对应的主密钥需原样单独保管，恢复时须保持原始大小写。主密钥及其文件路径不写入备份设置、报告、命令行或 MVC 演练进程。

使用[工作台生成的主密钥](../platform/artifact-signing.md#配置主密钥)时，`create` 在未配置签名环境变量的情况下从实时数据库所在目录读取 `.sspks-signing/master.key`。它只向离线凭证校验器提供位置，不复制文件。整卷备份需另行排除该目录。使用平台账号将原文件另存到独立加密介质上，并保留 0700 的私有目录和 0600 的文件权限，禁止链接。

`preview` 和 `drill` 不会从备份目录寻找密钥。以持有副本的账号运行，在运维环境设置 `SPK_SIGNING_MASTER_KEY_FILE` 为可信副本的绝对路径。文件内容为 64 个十六进制字符，无换行。若设置了非空的 `SPK_SIGNING_MASTER_KEY`，平台和备份校验器将优先使用它。密钥不匹配时先核对原始配置和副本，勿覆盖现有文件。

恢复控制台会交换整个数据目录。切换前先将对应主密钥保存在运行目录和演练目录之外，并为平台和恢复控制台配置同一外部文件或环境值。手动恢复也可在停写后将私有目录及原密钥按原权限恢复至数据库所在目录，再启动平台。

- `create`、`preview` 和 `drill` 复核证书指纹、签发身份及历史签名与制品元数据的绑定。离线校验器用恢复出的活动私钥签署证书字节，再用对应公钥验签。缺少或用错主密钥、私钥与证书不匹配、历史签名损坏都会使检查失败。未启用签名时无须提供该密钥。
- 启用签名的备份报告包含 `counts.signingCertificates` 和 `counts.artifactSignatures`。后者包含换签历史。`counts.credentials` 包含一份活动私钥密文。请在完成证书轮换或撤销后重新备份。旧副本保留备份时的信任状态，生产恢复前须核对备份后发生的撤销记录和当前证书指纹。
- 基础演练核对所有已发布文件的内容与摘要。已撤销证书的历史记录以及尚待补签的包仍可备份。接口演练只向测试机型提供当前策略允许下载的制品，并要求至少一个符合条件的本地包。
- systemd 从 `/etc/sspks-platform.env` 为平台和备份服务加载主密钥。Compose 将该变量传入平台容器，镜像内的脚本位于 `/app/sspks_backup.py`。运行容器内的备份任务时需另行挂载受保护的独立备份目录。macOS 升级包附带 `runtime/sspks_backup.py`，为平台服务与备份任务分别配置同一主密钥。初始化和轮换证书需要运行 Java 的环境提供可执行的 `keytool`。

## 手动创建

示例采用 systemd 安装布局。先按实际配置核对数据库、制品和依赖目录。备份目标须独立，权限为 0700。未引用依赖归档时可省略 --dependencies。有引用且省略该选项时，脚本会读取平台环境的 `SPK_BUILD_DEPENDENCY_ARCHIVES`。

```sh
python3 /opt/sspks-platform/sspks_backup.py create \
    --database /var/lib/sspks-platform/data/platform.db \
    --artifacts /var/lib/sspks-platform/data/artifacts \
    --dependencies /var/lib/sspks-platform/data/dependencies \
    --jar /opt/sspks-platform/platform.jar \
    --root /var/lib/sspks-backups --keep 7
```

先在目标下临时创建、检查并原子改名，成功后才按份数淘汰本工具生成的旧目录。格式异常、含额外文件或不能确认归属的目录会被跳过。失败时命令非零退出。若配置 --notify-program /受信程序的绝对路径，失败时调用该程序并传递单个参数 SSPKS_BACKUP_FAILED，环境只保留基础 PATH。告警目的地和认证由该程序管理。

## 定时执行

发行包附带 sspks-backup.service 和 sspks-backup.timer。默认每天本机时间 02:00 创建一份并保留七份。安装前检查当前部署目录、挂载点、账号和可用空间。仅在需要自动备份的服务器上显式启用。下面的命令从已解压并校验过的发行目录运行。

```sh
sudo install -m 0644 sspks_backup.py /opt/sspks-platform/sspks_backup.py
sudo install -m 0644 sspks-backup.service sspks-backup.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl start sspks-backup.service
sudo systemctl status sspks-backup.service
sudo systemctl enable --now sspks-backup.timer
```

可在受限的 /etc/sspks-backup.env 中覆盖 SSPKS_BACKUP_DATABASE、SSPKS_BACKUP_ARTIFACTS、SSPKS_BACKUP_ROOT、SSPKS_BACKUP_KEEP。需要归档和通知时可设 SSPKS_BACKUP_OPTIONS="--dependencies /实际归档目录 --notify-program /实际通知程序"。变更备份根目录时须为服务配置对应的 ReadWritePaths。通过 systemctl edit sspks-backup.timer 修改执行时刻。其他系统的调度器可定时执行同一条 create 命令。

## 不存管理员密码的定期复核

先从独立记录取回清单摘要 `DIGEST` 和与备份配对的可信发行版 `JAR`，`BACKUP` 指向一份备份的子目录。涉及密文或签名时，仍需从受保护环境提供对应主密钥。为每次演练分配一个尚不存在、位于备份根目录之外的输出目录 `NEW_DRILL`。

```bash
python3 /opt/sspks-platform/sspks_backup.py verify \
    --backup "$BACKUP" --jar "$JAR" --digest "$DIGEST"
python3 /opt/sspks-platform/sspks_backup.py rehearse \
    --backup "$BACKUP" --jar "$JAR" --digest "$DIGEST" --output "$NEW_DRILL"
```

`verify` 只读核对原始文件、数据库完整性和引用、可信 JAR、凭证及签名。缺少独立摘要、提供错误版本或校验失败时返回非零退出码。`rehearse` 会重复上述检查，将备份复制到隔离目录，复核副本，再通过平台离线下载逻辑逐条读取已发布的 SPK。两条命令均不启动服务或调度。

复核成功后查看 `rehearsal-result.json` 的 `manifestSha256`、`completedAt` 和 `downloadsVerified`。空目录的下载计数为 0。此流程没有验证管理员登录，`offlineAdminVerified` 为 `false`。控制台切换仍需通过下述正式演练。保管好包含数据库和制品的隔离副本，按计划控制演练频率与磁盘容量。

### 每周演练示例

以下示例使用已有的 systemd 部署。单独创建仅演练账号可写的目录 `/var/lib/sspks-rehearsals`，权限设为 `0700`。把脚本保存为 `/opt/sspks-platform/check-recovery.sh`，由运维账号维护，禁止演练账号改写。

```sh
#!/bin/sh
set -eu
umask 077
unset SSPKS_DRILL_PASSWORD
stamp=$(date -u '+%Y%m%dT%H%M%SZ')
exec /usr/bin/python3 /opt/sspks-platform/sspks_backup.py rehearse \
    --backup "$BACKUP" --digest "$DIGEST" --jar "$JAR" \
    --output "/var/lib/sspks-rehearsals/$stamp"
```

在权限为 `0600` 的 `/etc/sspks-rehearsal.env` 中设置 `BACKUP`、`DIGEST`、`JAR` 和校验所需的模块主密钥。由可信备份任务或运维人员在备份成功后同步更新这三个值。示例每周只验证这里指定的副本。不要临时从待验证目录读取 `manifest.sha256` 代替独立摘要。备份留存期须覆盖演练时间。

将以下内容分别放入 `sspks-rehearsal.service` 和 `sspks-rehearsal.timer`。示例账号需可读备份和可信 JAR，无需生产目录写权限、管理员密码、服务控制命令或 Docker 套接字。

```ini
[Service]
Type=oneshot
User=sspks-platform
EnvironmentFile=/etc/sspks-rehearsal.env
ExecStart=/bin/sh /opt/sspks-platform/check-recovery.sh
PrivateTmp=true
PrivateNetwork=true
ProtectSystem=strict
ReadWritePaths=/var/lib/sspks-rehearsals
NoNewPrivileges=true
TimeoutStartSec=6h
```

```ini
[Timer]
OnCalendar=Sun *-*-* 04:30:00
Persistent=true

[Install]
WantedBy=timers.target
```

部署后先单次启动 `sspks-rehearsal.service` 并核对结果文件，再启用定时器。监控服务退出码、磁盘余量和最近成功时间。出现错误时保留原备份和历史成功结果，先复核版本和密钥。此任务不清理旧目录，也无权切换生产数据。

## 回滚目录保护预览

在没有进行升级的时段，传入实际安装目录和所有备份根目录。其他任务、离线演练、外部启动脚本仍在使用的目录或文件用 `--reference` 逐项声明。两种路径都可重复传入。

```bash
python3 /opt/sspks-platform/sspks_backup.py rollback-preview \
    --install "$INSTALL" --backup-root "$BACKUP_ROOT" \
    --reference "$PINNED_ROLLBACK" --protect-days 30 --keep 2
```

此命令只读盘点安装目录直属的 macOS `rollback.XXXXXX` 和 systemd `release.XXXXXX`，只输出 JSON，不提供删除操作。

- `KEEP` 表示有保护原因。默认保留最近两份可识别的完整目录，时间并列时全部保留。目录树中任何文件在最近 30 天内变动也受保护。
- 当前发行修订或 JAR 摘要、备份清单引用的 JAR、安装目录直属符号链接指向的位置和显式引用均受保护。systemd 目录同时核对旧版和 `incoming` 内的新版 JAR。目录异常、含非常规文件、硬链接或未完成的切换时保留该目录。任何备份清单无法核对时整批保留。
- `REVIEW` 表示在本次检查范围内未发现保护原因，`reviewBytes` 是待复核文件的逻辑总字节数。脚本无法发现未传入的外部引用或外部备份。预览仅读取清单及数据库核对引用，完整文件校验应执行 `verify`。

## 预览和基础演练

指定一个位于备份根目录之外、尚不存在的演练目标。下例使用 Bash，BACKUP、JAR 和 DIGEST 分别指向要验证的备份子目录、单独保管的原版 JAR 和先前另存的清单摘要。先从受保护环境载入该备份对应的主密钥。

```bash
python3 /opt/sspks-platform/sspks_backup.py preview \
    --backup "$BACKUP" --jar "$JAR" --digest "$DIGEST" --output /srv/drills/sspks-check

(
    read -r -s -p '演练账号密码 ' SSPKS_DRILL_PASSWORD
    export SSPKS_DRILL_PASSWORD
    python3 /opt/sspks-platform/sspks_backup.py drill \
        --backup "$BACKUP" --jar "$JAR" --digest "$DIGEST" \
        --output /srv/drills/sspks-check --admin "$ADMIN_USER"
)
```

预览核对版本、清单、文件、外键、修订格式、目标容量及凭证解密，不创建演练目标。演练用备份中的管理员账号和密码哈希调用平台认证管理器，在新目录再次验证副本。针对每条已发布记录，调用平台完整下载响应，读取响应流并核对 ETag、字节数和摘要。成功后落盘 drill-result.json，记录通过的发布文件数量和核验时间。失败时不会覆盖现有实例。

基础演练适合没有公开制品的空库或仅需核对文件的场景。要确认恢复后能否登录和从目录下载，请执行下方接口演练。它会先完成全部基础检查。

## 接口演练

### 随发行版本准备工具

构建机在打包同一版服务后执行以下命令。使用该次构建的 `target/test-classes`、原版 JAR 和 Maven 本地仓库中对应版本的 Spring Test JAR。若发行构建跳过测试编译，先在同一源码版本运行 `mvn -o -f server/pom.xml test-compile`。将 `SPRING_TEST_JAR` 设为该依赖的实际路径，`MVC_JAR` 指向尚不存在的工具文件。

```bash
python3 deploy/tools/sspks_backup.py pack-mvc \
    --jar "$JAR" --classes server/target/test-classes \
    --spring-test "$SPRING_TEST_JAR" --output "$MVC_JAR"
```

保管好生成的演练工具和输出的 `mvcSha256`。它是可执行文件，和平台 JAR 一并放在备份目录以外，摘要另存于可信位置。工具使用编译好的测试入口和 Spring Test，服务端的生产 JAR 无需引入测试依赖。构建命令会核对 Spring 版本，演练命令会核对工具与平台 JAR 的摘要。

### 核验登录、目录和下载

将 `MVC_DIGEST` 设为构建时记录的 `mvcSha256`。将 `DSM_UNIQUE` 和 `DSM_FIRMWARE` 设为目标机型的完整 unique 标识和 DSM 版本，格式分别为 `synology_芯片代号_机型` 和 `主版本.次版本-构建号`。演练仅用这两个值构造目录请求，无需提供 NAS 地址或登录信息。每个机型使用一个新输出目录。目标文件系统需支持硬链接，并预留一份临时数据库、工具和 DSM 索引所需空间。

```bash
(
    read -r -s -p '演练账号密码 ' SSPKS_DRILL_PASSWORD
    export SSPKS_DRILL_PASSWORD
    python3 /opt/sspks-platform/sspks_backup.py drill \
        --backup "$BACKUP" --jar "$JAR" --digest "$DIGEST" \
        --admin "$ADMIN_USER" --output /srv/drills/sspks-mvc \
        --mvc "$MVC_JAR" --mvc-digest "$MVC_DIGEST" \
        --device "$DSM_UNIQUE" --firmware "$DSM_FIRMWARE"
)
```

演练通过 MockMvc 在进程内执行原版 JAR 的安全过滤器、控制器和数据库服务。它使用临时数据库记录登录审计，用演练副本中的 SPK 重建临时索引，退出时移除临时目录。以下任一检查失败，命令会提示失败阶段并以非零状态退出，不会交付演练目录。

1. 先确认匿名请求 `/api/admin/me` 返回 401。读取 `/api/public/csrf` 的令牌和 Cookie，提交 `/api/login`，用新会话访问管理员接口，核对身份。
2. 匿名访问 `/api/public/packages`，核对公开版本、包内 INFO、数据库元数据和 SHA-256。沿用备份中的私有套件设置和自动化策略。
3. 匿名提交 `POST /repository`，要求指定机型和固件的目录至少有一个本地包。核对每个条目的标识、版本、大小和链接，重复条目、陌生链接或空目录都会中止演练。
4. 依照目录中的链接路径，从本地下载接口按 4 MiB 分段读取每个套件，核对 206、Content-Range、ETag、累计字节数、目录 MD5 和制品 SHA-256。

成功后，标准输出和目标目录中的 `drill-result.json` 保留一致的结果。`downloadsVerified` 包含所有已发布文件，可能包含私有套件和旧版。`mvc` 字段仅在接口演练通过后出现，记录目标机型、固件、工具摘要、管理员会话验证结果、网页公开版本数、DSM 实际下载数与累计字节数。两处数量可以不同。

要在构建机复测此流程，可在仓库根目录运行以下命令。传入 `SSPKS_BACKUP_TEST_SPRING` 才会执行包含接口演练的用例。

```bash
SSPKS_BACKUP_TEST_JAR="$JAR" SSPKS_BACKUP_TEST_SPRING="$SPRING_TEST_JAR" \
    python3 -B -m unittest discover -s deploy -p 'test_sspks_backup.py' -v
```

## 验证边界

接口演练使用隔离的本地目录地址，关闭第三方实时聚合，不启动主应用、后台调度、Webhook、Worker、NAS 连接或网络监听。它不验证浏览器、反向代理、实际内外网分流、DSM 实机安装或生产切换。演练副本仍保留原有调度配置，禁止直接作为在线服务启动。生产切换需另行安排维护窗口，先暂停调度、Webhook、Worker 和设备写入，核对恢复目标与旧库回退位置，并在隔离网络中检查目录和浏览器登录后再开放服务。

## 独立恢复控制台

平台主服务不可用时，可在可信运维主机单独启动 `deploy/tools/sspks_recovery.py`。把它与同版 `sspks_backup.py` 放在一起。控制台使用上文的预览和完整 MVC 演练。默认只能预览和演练。恢复页不依赖平台登录会话，也不接收密码、路径、连接地址或命令。

### 准备运维配置

使用管理恢复目录的本机账号准备一个权限为 0600 的 JSON 文件。下例中所有路径、机型、编号和摘要占位符都要按实际部署替换。摘要须从独立保管的可信记录取得。可以在 `backups` 中登记多组备份编号和对应摘要。页面只显示这些编号。

```json
{
  "root": "/srv/sspks-backups",
  "live": "/srv/sspks/data",
  "jar": "/opt/sspks-platform/platform.jar",
  "mvc": "/opt/sspks-platform/drill.jar",
  "mvcSha256": "填写构建时记录的mvcSha256",
  "admin": "演练管理员账号",
  "device": "填写目标机型的unique标识",
  "firmware": "填写DSM版本和构建号",
  "backups": {
    "填写备份目录名": "填写备份时另存的manifestSha256"
  }
}
```

- 备份根目录需要 0700。运行目录 `live` 是专门存储本平台数据的常规目录，和备份根目录相互独立。控制台账号须拥有该目录及上级目录，其他账号和组不能有写权限。演练在同级的新目录进行。若在新主机恢复，可先准备一个空的运行目录。
- 工具、配置和控制程序存放在这两个目录之外。使用可信安装的 Java 及受限的运维账号，准备对应版本的主密钥。演练密码只在可信终端输入，也可以由运维进程预置 `SSPKS_DRILL_PASSWORD`。
- 启动后在同一主机的浏览器打开终端显示的完整地址。该地址包含本次进程的管理令牌，请勿复制到聊天、日志或书签。脚本只监听 127.0.0.1，检查 Host、Origin 和请求令牌，不允许跨域。页面加载后会从地址栏移除令牌，重新打开请使用终端原始地址。停止控制台即撤销该令牌。

```sh
python3 /opt/sspks-platform/sspks_recovery.py --config /etc/sspks/recovery.json
```

先选择已授权的备份并预览，核对清单摘要、项目、流水线和制品数量。再执行接口演练，核对登录和 DSM 兼容版本实际下载数量。没有适配当前机型且可公开下载的 SPK 时，演练会停止。每次演练会留下一个独立的 `.sspks-drill-*` 私有目录，复核后按运维策略处理。

### 授权切换和失败回切

只在具备明确维护窗口和停写机制的环境开启。将以下四个字段补充到同一份配置，重启恢复控制台。端口必须指向本机平台服务。控制程序由该部署的运维人员提供，填写绝对路径和独立保存的 SHA-256。程序须属于控制台账号或 root，限制其他人写入。

```json
{
  "allowSwitch": true,
  "platformPort": 18090,
  "control": "/opt/sspks-platform/recovery-control",
  "controlSha256": "填写运维控制程序的SHA-256"
}
```

控制程序接收以下四个固定动作之一。工作目录为程序所在目录，环境只含基础 PATH。不能依赖浏览器输入、交互式 sudo 或控制台继承的密码。每个动作限时 120 秒，只有退出码 0 代表完成。先用测试部署逐一验证这些动作。

| 动作 | 控制程序的职责 |
| --- | --- |
| `stop` | 隔离外部流量，暂停调度、Webhook、Worker、设备写入和主服务。已经停机时也要能重复执行。 |
| `stopped` | 核对所有写入已停止，旧进程和数据库连接已经退出。不能确认就返回失败。控制台另行检查本机服务端口已关闭。 |
| `start` | 在维护隔离下使用固定的可信 JAR、运维密钥与运行目录启动主服务。保持自动任务及外部写入隔离。 |
| `verify` | 在本机 `/api/health` 返回成功和 UP 后复核真实运行目录、进程与部署特有的健康条件。 |

1. 切换将替换整个 `live` 目录。恢复后使用备份中的 `platform.db`、`artifacts`、`dependencies`。原目录全部保留，其他文件和备份时间之后的新增记录不会合并。外部环境、主密钥和部署程序保持原样。备份里的 `settings.json` 随演练报告另存，供核对环境差异。切换前核对签名撤销状态、未完成任务及实际部署的数据路径。
2. 演练成功后 15 分钟内，在页面按提示输入本次确认词。控制台重验候选数据、清单、主密钥和控制程序摘要，确认同卷原子交换能力，再执行停写和交换。Linux 需要 renameat2，macOS 需要 renamex_np。目录为独立挂载点、服务仍在监听或停写未确认时不会交换。
3. 新服务启动或验证失败时，控制台先再次确认停写，原子换回原目录并重新验证原服务。成功切换时，演练目录下的 `data` 保留旧数据。成功回切时，此处保留失败的候选数据。页面会显示存放记录的演练目录。生产流量和自动任务需在业务核对后由运维解除隔离。
4. 如进程中断、无法确认停写或回切未能验证，请保持维护隔离。运行目录同级的 `.sspks-<运行目录名>.switching` 会阻止新的切换。根据其中的 `stage` 找到演练目录，对比 `original`、`candidate` 的设备号与 inode、阶段记录和当前目录实际身份。人工复核服务和数据一致性后再归档中断标记，禁止在状态不明时直接重试。

回归命令使用上文的两个测试变量。用例在临时目录验证真实 MVC 演练、受限本机接口、目录交换与模拟服务失败回切，不会调用实际部署的服务管理器。

```bash
SSPKS_BACKUP_TEST_JAR="$JAR" SSPKS_BACKUP_TEST_SPRING="$SPRING_TEST_JAR" \
    python3 -B -m unittest discover -s deploy -p 'test_sspks_recovery.py' -v
```

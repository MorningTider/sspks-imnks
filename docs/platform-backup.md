# 平台备份与隔离恢复演练

备份工具位于 `deploy/sspks_backup.py`。使用 Python 3.9 及以上、支持 JSON 的 SQLite、Java 21 和本次发行包中的平台 JAR。命令在运维主机本地执行，无远程管理接口。先在备份目标之外另存这一版可信 JAR、部署文件和各模块主密钥。

## 备份范围

- SQLite 在线备份 API 读取已提交的 WAL 内容。完整数据库包含账号哈希、平台策略、项目、工作流及修订、设备配置和凭证密文。
- 按数据库记录读取所有仍保有文件的 SPK，并复制组包修订固定的依赖归档。已经永久清理的记录保留在库中。正在删除的制品、缺失文件和摘要不匹配都会阻止新副本生效。
- 清单记录备份格式、平台 JAR 摘要、文件大小、SHA-256 和数量。备用机器须保留同一份 JAR。另行保存命令输出的清单摘要，演练时可用它核对备份。
- 公开地址、上游调度和部分运行参数采用环境变量白名单写入 settings.json。外部环境文件、主密钥、外部数据库、NAS 应用数据、镜像缓存和临时构建目录需单独管理。备份整体包含内部配置和账户信息，存放在受保护的加密卷并限制目录权限。
- 密文使用平台自身的解密实现核对。按数据库实际用到的模块从受限环境载入 SPK_AI_MASTER_KEY、SPK_GIT_CREDENTIAL_MASTER_KEY、SPK_WEBHOOK_MASTER_KEY、SPK_DEPENDENCY_MASTER_KEY、SPK_EXTERNAL_SOURCE_MASTER_KEY 和 SPK_DEVICE_MASTER_KEY。镜像源沿用平台已有的 Git 主密钥回退设置。

## 套件签名和恢复

启用平台独立签名后，备份会保存签名策略、X.509 证书、活动证书的私钥密文和历次制品签名。单独保管对应的 `SPK_SIGNING_MASTER_KEY`，它是 64 位十六进制字符串，恢复时须保持原始大小写。主密钥不写入备份设置、报告、命令行或 MVC 演练进程。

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
python3 deploy/sspks_backup.py pack-mvc \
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
    python3 -B -m unittest deploy.test_sspks_backup -v
```

## 验证边界

接口演练使用隔离的本地目录地址，关闭第三方实时聚合，不启动主应用、后台调度、Webhook、Worker、NAS 连接或网络监听。它不验证浏览器、反向代理、实际内外网分流、DSM 实机安装或生产切换。演练副本仍保留原有调度配置，禁止直接作为在线服务启动。生产切换需另行安排维护窗口，先暂停调度、Webhook、Worker 和设备写入，核对恢复目标与旧库回退位置，并在隔离网络中检查目录和浏览器登录后再开放服务。

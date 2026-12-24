# 平台备份与隔离恢复演练

备份工具位于 `deploy/sspks_backup.py`。使用 Python 3.9 及以上、支持 JSON 的 SQLite、Java 21 和本次发行包中的平台 JAR。命令在运维主机本地执行，无远程管理接口。先在备份目标之外另存这一版可信 JAR、部署文件和各模块主密钥。

## 备份范围

- SQLite 在线备份 API 读取已提交的 WAL 内容。完整数据库包含账号哈希、平台策略、项目、工作流及修订、设备配置和凭证密文。
- 按数据库记录读取所有仍保有文件的 SPK，并复制组包修订固定的依赖归档。已经永久清理的记录保留在库中。正在删除的制品、缺失文件和摘要不匹配都会阻止新副本生效。
- 清单记录备份格式、平台 JAR 摘要、文件大小、SHA-256 和数量。备用机器须保留同一份 JAR。另行保存命令输出的清单摘要，演练时可用它核对备份。
- 公开地址、上游调度和部分运行参数采用环境变量白名单写入 settings.json。外部环境文件、主密钥、外部数据库、NAS 应用数据、镜像缓存和临时构建目录需单独管理。备份整体包含内部配置和账户信息，存放在受保护的加密卷并限制目录权限。
- 密文使用平台自身的解密实现核对。按数据库实际用到的模块从受限环境载入 SPK_AI_MASTER_KEY、SPK_GIT_CREDENTIAL_MASTER_KEY、SPK_WEBHOOK_MASTER_KEY、SPK_DEPENDENCY_MASTER_KEY、SPK_EXTERNAL_SOURCE_MASTER_KEY 和 SPK_DEVICE_MASTER_KEY。镜像源沿用平台已有的 Git 主密钥回退设置。

## 手动创建

示例采用 systemd 安装布局。先按实际配置核对数据库、制品和依赖目录。备份目标须独立，权限为 0700。未引用依赖归档时可省略 --dependencies。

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

## 预览和演练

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

工具不启动应用上下文、后台调度、Webhook、Worker、NAS 连接或网络监听，也不模拟浏览器登录及 DSM 实机请求。演练副本仍保留原有调度配置，禁止直接作为在线服务启动。生产切换需另行安排维护窗口，先暂停调度、Webhook、Worker 和设备写入，核对恢复目标与旧库回退位置，并在隔离网络中检查目录和浏览器登录后再开放服务。

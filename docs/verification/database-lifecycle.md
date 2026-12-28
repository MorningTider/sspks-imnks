# 数据库一致性备份与数据检查

[手册首页](../README.md) · [验收与设备](README.md) · [套件生命周期](lifecycle.md) · [设备验收](nas-execution.md)

在组包修订的套件生命周期里展开「数据库一致性备份与数据检查」，选择一种数据库，至少配置一项表检查。发布后，新 SPK 内的钩子以拥有套件数据目录的非 root 账号运行。需要同样的功能时可以导入以下策略 JSON。清理开关在组包修订单独配置。

```json
{
  "paths": ["settings"],
  "rules": {
    "database": {
      "engine": "SQLITE",
      "file": "data/store.db",
      "checks": [
        {"table": "records", "minimumRows": 1, "keyColumn": "id", "keyValue": 1, "valueColumn": "title"},
        {"table": "folders"}
      ]
    },
    "lifecycle": {"allowRestore": true}
  }
}
```

- `file` 是相对于套件数据目录的单一普通文件。禁止通配符、链接或挂载点。不要把数据库、日志或其上级目录重复加入文件快照。需要目标 Python 3 自带 sqlite3 模块。钩子用 [SQLite 在线备份接口](https://docs.python.org/3/library/sqlite3.html#sqlite3.Connection.backup)读取已提交数据，生成独立文件后执行完整性快检。
- `checks` 允许 1 至 16 项。名称采用英文字母或下划线开头的简单标识符，最长 63 个字符，可包含数字。每项要求表可查询、行数达到 `minimumRows`（默认 0），升级后行数不能低于备份基线。若业务会主动清表，请选择其他稳定表。
- 成对填写 `keyColumn`、`keyValue` 可要求指定键只匹配一条记录。键值和最低行数支持 0 至 2147483647 的整数。键值属于公开的组包配置，请选用无敏感含义的固定测试记录。可再填 `valueColumn` 比对该行一个非空值（允许空字符串，最长 64 KiB）。样本摘要只保存在设备本地清单，不回传列值。行数和抽样无法证明每条记录都相同。
- 初装及普通启动检查表、最低行数和指定记录。升级前先备份并采集基线，再运行原脚本。升级完成后须通过服务、HTTP（如配置）、行数和样本检查。失败会返回非零状态并保留副本。验收任务要求延迟清理时，任务放行前会重新检查。关闭清理仍执行检查。
- 自动清理只删除本次升级登记的 `.sspks-databases/` 下数据库副本、清单与凭据，检查所属套件、修订、策略、文件身份和摘要。历史副本、隔离恢复目录与独立导出均保留。文件快照使用另一套清单。数据库策略与自动目录切换互斥，避免应用目录已回退、数据库仍处于新版的状态。

## PostgreSQL 和 MySQL

把上例的 `rules.database` 换为下列配置。MySQL 用 `MYSQL`。关闭 `allowRestore` 时省略 `restoreProfile`。只填写本地连接配置名，禁止上传口令、连接串或自定义 SQL。

```json
{
  "engine": "POSTGRESQL",
  "name": "demo",
  "profile": "origin",
  "restoreProfile": "isolated",
  "checks": [{"table": "records", "minimumRows": 1}]
}
```

在 NAS 的 `/var/packages/<套件ID>/etc/sspks-db/` 下按配置名预置 `origin.conf` 和 `isolated.conf`。若 DSM 设置了 `SYNOPKG_PKG_ETC`，以该目录为准。目录 0700、文件 0600，归套件账号所有，放在备份范围以外。文件严格按以下五行排列，密码在设备本地填入，遵守对应客户端的转义规则。MySQL 首行改为 `[client]`。只接受回环地址，恢复端必须使用独立端口和独立的隔离实例，禁止两个端口代理同一实例。

```ini
[sspks]
host=127.0.0.1
port=5432
user=backup_reader
password=<设备本地配置>
```

- PostgreSQL 使用[服务文件](https://www.postgresql.org/docs/current/libpq-pgservice.html)、`psql` 和 [pg_dump](https://www.postgresql.org/docs/current/app-pgdump.html) 的自定义格式。检查 public 下的表。恢复需目标环境提供 createdb、pg_restore 和创建新库权限，使用单事务且不恢复原属主与授权。
- MySQL 8 使用 mysql 和 [mysqldump](https://dev.mysql.com/doc/refman/8.0/en/mysqldump.html) 的单事务模式。只支持全部为 InnoDB 表的数据库，检测到视图或非事务表会拒绝。恢复账号仅在隔离服务授权建库和导入。另行管理存储过程、事件、账号、权限及服务器配置。
- 客户端须在 DSM 脚本的 PATH 中。源账号应只读，保证能读到全部需导出的对象。停止其他写入和 DDL，服务端导出前后均复核采样结果，期间变化即停止升级。文件快照与逻辑导出各自完成，不提供跨库事务。客户端错误输出不会写入设备日志。生产账号和主机的真实权限、客户端版本与空间需事前在测试机验证。

## 恢复演练

启用隔离恢复并关闭自动清理，做一次受控测试升级。以套件账号在该版本的 scripts 目录执行以下命令。文件名取自套件数据目录的 `.sspks-databases/`。

```sh
./sspks-restore --database '<套件ID>-<24位十六进制>.db'
```

工具复核备份身份、版本和 SHA-256。SQLite 恢复到全新私有目录，服务端恢复到新建的 `sspks_restore_*` 数据库。只有行数和指定样本与基线完全相同才输出位置。失败不删除原副本或已创建的隔离库。请在隔离环境复核并按应用流程切换，工具不覆盖现用数据库。只恢复可信副本，摘要无法证明来源，禁止让恢复实例访问生产网络。

授权隔离恢复后，测试设备停机时可独立创建一份副本。此命令不替换当前升级凭据，输出可用于上述隔离恢复的文件名。

```sh
/usr/bin/python3 -IB ./sspks-upgrade '<套件ID>' '<当前版本>' 0 backup-database
```

本地回归可在 worker 目录执行 `python3 -B -m unittest tests.test_database tests.test_upgrade`。额外的 `SSPKS_DATABASE_TESTS=postgresql,mysql python3 -B -m unittest tests.test_database_clients` 需要本地 PostgreSQL 工具及已有的 mysql:8.0 镜像，使用临时 PostgreSQL 集群和断网 MySQL 容器，测试后关闭。

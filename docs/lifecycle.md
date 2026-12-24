# 套件生命周期

[工作台手册](README.md) · [组包和原脚本副本](publishing.md)

在「编排流水线 → 生成正式 SPK」或构建任务的组包修订中，启用「套件生命周期」。展开「预览生成的脚本动作与权限」，核对检查顺序、访问范围和应用原有脚本。保存并审批新修订，再选择它构建 SPK。旧修订、已发布文件和 NAS 上已安装的程序保持原样。

规则按修订保存，不根据应用名称选取行为。关闭规则保留原有脚本。开启后 Worker 将需包装的原脚本保留为 `scripts/sspks-original-*`，保留参数及失败退出码，用 `scripts/sspks-upgrade` 执行审批过的规则。目标环境需能运行 `/usr/bin/python3`。平台不为这些操作提升运行账号权限。

## 配置示例

下列 JSON 可以直接在组包表单中导入。示例目录、端口、最低版本和就绪接口需根据应用实际情况设置。导入只更新表单草稿，清理开关单独保存。

```json
{
  "paths": ["settings", "state"],
  "healthPort": 8200,
  "healthPath": "/health",
  "rules": {
    "attempts": 10,
    "checkPorts": [8200],
    "lifecycle": {
      "minimumFreeMiB": 512,
      "minimumVersion": "1.2-3",
      "persistentPaths": ["settings", "state"],
      "protectUninstall": true,
      "verifyStart": true,
      "verifyStop": true,
      "allowRestore": true
    }
  }
}
```

`rules.lifecycle` 整体可省略。空间和版本留空时跳过相应检查，四个布尔开关均默认关闭。目录相对于 `SYNOPKG_PKGVAR`，最多 32 条，不能使用绝对路径、通配符、链接或挂载点。持久化目录和快照路径独立配置。需要备份的目录必须列入 `paths` 或 `rules.optionalPaths`。备份仅包含本地文件，数据库应在停止写入后连同日志文件一起备份。外部数据库需采用数据库自身的备份方案。

## 各阶段如何执行

| 阶段 | 平台行为 |
| --- | --- |
| 首次安装 | `preinst` 检查端口、冲突套件及目标卷剩余空间。原 `postinst` 成功后创建缺失的持久化目录，新建目录权限为 0700。 |
| 升级前 | 旧服务停止后，新包 `preupgrade` 读取 `SYNOPKG_OLD_PKGVER`，按平台数字段规则比较最低已装版本。配置下限时，缺失或无法识别旧版本会阻止升级。复核目录读写和进入权限、空间、端口与冲突项，生成快照，再执行原升级脚本。 |
| 升级后 | 原 `postupgrade` 成功后复核目录，缺失时保留副本。启用清理才写入待检查标记。 |
| 启动 | 默认仅在待清理时检查原服务脚本的 `status` 返回 0，按需再核验本机 HTTP 状态和版本字段。开启 `verifyStart` 后每次启动都检查，未通过时向 DSM 报告失败。 |
| 停止 | 开启 `verifyStop` 后，原脚本停止成功后还须确认 `status` 返回 3。只适用于遵循该退出码约定的服务。两种检查共用 `rules.attempts`，默认尝试 30 次，间隔 1 秒。 |
| 卸载 | 开启 `protectUninstall` 需要配置持久化目录。目录非空时阻止卸载，先导出并核对数据，再移出目录。升级替换时跳过此保护及首次安装的建目录动作。原卸载脚本仍由应用维护。 |

`minimumFreeMiB` 是可用空间的最低门槛，设定时请计入解包、快照、数据迁移的临时占用。参考群晖的[脚本顺序和服务状态约定](https://help.synology.com/developer-guide/synology_package/scripts.html)及[套件环境变量](https://help.synology.com/developer-guide/synology_package/script_env_var.html)。

## 启动后清理与隔离恢复

清理随成功启动触发，无需 NAS 定时任务。尚未启动、启动失败、版本不符或就绪检查失败时保留副本。下次启动会重试。平台快照位于套件数据目录的 `.sspks-snapshots/`，只清理本次升级登记且套件 ID、版本、文件身份都匹配的快照。旧版无清单的归档、同版本其他尝试产生的副本、用户手动备份及历史 SPK 均保留。原脚本副本按单独的 [scriptBackup 规则](publishing.md#两种副本的清理范围) 处理。

开启 `allowRestore` 并配置必选快照路径后，组包会生成 `scripts/sspks-restore`，记录快照 SHA-256。演练时先关闭自动清理，使用隔离测试设备，为同一套件准备两版 SPK，修改一份测试数据后升级，核对归档和同名 JSON 清单。以有权访问本套件数据的账号调用新修订内的恢复工具。以下命令将两个参数替换为实际值。

```sh
'/var/packages/<套件ID>/scripts/sspks-restore' '<快照文件名>.tar'
```

工具只接受单个文件名。它核对套件归属、归档身份和摘要，再输出私有的 `restore-*` 目录。该目录保留文件内容和相对层级，不套用归档内的属主和权限。越界路径、符号链接、外部硬链接和特殊文件会使恢复失败。演练目录、当前数据与原快照各自独立。核对数据库、配置及应用版本兼容性后，再按应用的停机恢复流程切换数据。工具不会自动替换在线数据库、回退已安装的 SPK 或恢复原脚本生成的副本。清理完成后无法再用已删除的快照恢复。

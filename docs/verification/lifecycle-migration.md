# 把已有组包修订迁到通用生命周期

[手册首页](../README.md) · [验收与设备](README.md)

在平台仓库根目录用 Python 3.9 或更新版本运行[离线迁移工具](../../deploy/tools/sspks_lifecycle_migration.py)。它沿用原修订中的服务脚本、升级脚本、INFO 和图标选择，用[生命周期策略](lifecycle.md)替换组包规则，并生成创建新修订的请求文件。工具不连接工作台或群晖，不执行应用代码，也不会审批、发布或改变当前流水线。

## 准备输入

1. 在工作台确认目标项目 ID、套件 ID 和「生成正式 SPK」节点正在使用的**已审批组包修订 ID**。多架构流程按每个架构分别核对。
2. 在已登录的工作台中保存 `GET /api/admin/builds/projects/{projectId}/pipelines` 的 JSON 响应为 `pipelines.json`，或单独保存对应的修订对象。该接口列出近期修订，找不到指定修订时请先核对来源。仅支持 `template=package` 的独立组包修订。[流水线模板](../projects/workflow-library.md)中的 `$bind` 只引用配方，无法从模板还原原始脚本。
3. 准备与组包表单相同的 `policy.json`，包含 `paths` 和可选的 `rules`、`healthPort`、`healthPath`。按应用核对实际数据目录、就绪接口、冲突套件和原脚本生成的副本。工具不会根据项目名称或文件名自动选择策略。
4. 原升级脚本若来自应用归档，解包后用 `--application` 指定含 `sspks-application.json`、`payload/`、`dsm/` 的目录。清单中的套件 ID 和版本须与组包修订的 INFO 一致。预检会按 Worker 规则合并应用提供的钩子，归档中的脚本可能覆盖修订中的同名脚本。配置了 `scriptBackup` 却缺少原 `preupgrade` 时拒绝生成请求。

输入和输出可能含内部脚本与路径。请在仓库外的私有目录中保存这些文件，不要导出浏览器 Cookie、请求头或会话。JSON 必须为 UTF-8，修订文件上限 16 MiB，策略文件上限 64 KiB。

## 预览并生成请求

下面的项目、修订、套件和文件路径均为示例。将它们换成准备好的值。首次演练建议用 `retain` 保留副本。确认需要在启动检查通过后清理本次副本时改为 `after-start`，并重新预览。

```sh
set -- --revisions "$HOME/migration/pipelines.json" \
  --project example-project --revision example-revision --package sample-web \
  --policy "$HOME/migration/policy.json" --cleanup retain

python3 -B deploy/tools/sspks_lifecycle_migration.py "$@"
```

默认只输出预览。检查 `requestPath`、`packageId`、`revisionId`、`changes`、清理开关、钩子列表及 `warnings`。变更列表只列出字段路径和变化类型，请打开策略文件核对具体值。**启用 `restoreOnStartFailure` 涉及替换数据目录**，应先在隔离环境验证停写条件、旧数据和版本兼容性。清理开关与恢复开关分别配置。

确认预览后，在同一个终端把 `REVIEW` 换成这次输出的 `reviewSha256`，再运行下列命令。

```sh
REVIEW='替换为预览返回的摘要'
python3 -B deploy/tools/sspks_lifecycle_migration.py "$@" \
  --expect "$REVIEW" --output "$HOME/migration/new-package.json"
```

摘要绑定所选修订、请求内容与实际生成的钩子及其权限。输入、脚本或生成器变化导致摘要不符时须重新预览。工具在本机临时目录中生成钩子并核对执行权限、解释器声明和策略约束，完成后删除临时目录。仅在有变更时新建权限为 `0600` 的请求文件，已存在的文件或链接不会被覆盖。目标目录的文件系统须支持硬链接。

## 复核与应用

- 输出文件是 `POST /api/admin/builds/projects/{projectId}/pipelines` 的请求体，需由具备权限的操作者在同一项目提交，沿用工作台的登录态和 CSRF 保护。旧修订有项目图标或上传图标时，草稿通过 `KEEP` 引用原修订。跨平台迁移时请在目标项目重新选择图标。
- 提交前重新确认活动流水线仍引用原修订。离线预览无法感知线上变化。服务端保存时会再次验证配方，并按当前项目重新计算署名和菜单。检查新修订的 INFO、实际脚本和权限，确认新 ID 与旧 ID 不同且尚未审批。
- 也可以在原组包节点导入 `policy.json` 并单独设置清理开关，再保存草稿。不要把完整请求体当作策略导入。
- 审批后，在测试流程选择新修订构建 SPK，按[测试设备验收步骤](nas-execution.md)检查安装、升级、失败保留与恢复。旧修订仍可复核。切换活动流程和更新 NAS 分别处理。

[迁移测试](../../deploy/tests/test_sspks_lifecycle_migration.py)覆盖独立修订、列表响应、不同套件 ID、脚本副本、目录快照、图标、摘要变化和拒绝覆盖。离线预检无法确认脚本运行结果、数据库一致性或实机兼容性。

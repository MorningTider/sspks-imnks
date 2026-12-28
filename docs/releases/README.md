# 平台发行与升级

[手册首页](../README.md) · [1.0.0 发行说明](1.0.0.md) · [下一阶段计划](../development/v1-follow-up.md)

本页用于更新工作台、前端和 Worker。要把应用 SPK 发布到套件源，请查看[套件发布手册](../platform/README.md)。当前分支可能已有发行标签之后的变更，操作前核对实际部署修订。

## 发行前

1. 核对目标提交、构建环境和[测试结果](../development/architecture.md#构建和测试)。运行文档、Worker 和部署检查。保留版本、提交、支持的安装方式和未完成项。
2. 选用[部署手册](../operations/operations.md)中对应平台的打包方式。macOS 和 systemd 包对照 `revision`、`SHA256SUMS` 和 [Worker 运行清单](../../worker/runtime.list)，确认后端、前端、Worker、验证配置来自同批构建。Compose 交付目录核对 `image`、`platform.tar` 和 `SHA256SUMS`，另行记录执行端版本。
3. 保留旧程序与[可恢复的备份](../operations/platform-backup.md)，确认升级时没有活动任务。先在隔离环境验证数据兼容性和回切步骤。

## 切换后

| 检查 | 验证结果 |
| --- | --- |
| 站点与 API | 健康接口返回 `UP`，首页可打开，重新登录后的版本与预期一致 |
| 执行端 | 与目标架构匹配的 Worker 或池管理器在线，试跑有日志和产物 |
| 套件目录 | 使用目标 NAS 参数查询，检查版本、下载地址和文件摘要 |
| 业务风险 | 记录失败与跳过项。平台自身升级成功不能代替套件升级和真实设备验收 |

若切换失败，先保留现场与日志，按[平台升级说明](../operations/operations.md#升级后的检查)核对程序是否已回切。原数据库无法由旧版读取时，按恢复演练结果决定数据恢复范围。

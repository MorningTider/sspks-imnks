# 验收、升级与设备

[手册首页](../README.md) · [配置流水线](../projects/README.md) · [发布候选](../platform/README.md)

## 先确定希望证明什么

| 要证明的结果 | 先做什么 | 通过后仍需关注 |
| --- | --- | --- |
| 包声明与目标设备兼容 | [按设备选择机型与回退供源](device-targets.md)、[静态校验](../projects/configuration.md#兼容性和审批)、[依赖分析](../platform/dependency-availability.md) | 运行库、驱动、权限和实际可用性 |
| 应用能启动和读写 | [自动验收](automatic-acceptance.md)、[按接口文档验证业务](automatic-business.md) | 用合成数据，核对断言、结果和未覆盖项 |
| 多个项目遵守相同验收要求 | [验收模板、审批和回滚](templates.md) | 各项目选择已审批修订，覆盖端口和路径后分别重验 |
| 平台升级保留强制检查 | [受信绑定与旧安装迁移](trusted-bindings.md) | 编辑和审批迁入参数、回滚历史、复核 Worker 执行版本 |
| 升级后保留原数据 | 已发布旧版基线、[生命周期和恢复](lifecycle.md)、[数据库一致性](database-lifecycle.md) | 必须覆盖真实的新旧版本对。同版重放不证明跨版本升级 |
| PostgreSQL 迁移可中断后重试 | [按契约校验日志、账本和回执](schema-verification.md) | 保留历史包、旧数据与实际迁移记录 |
| DSM 安装、升级、菜单可用 | [隔离测试机](nas-execution.md)、[主菜单验证](menu-verification.md) | 必须记录设备、DSM 版本、安装包摘要及执行结果 |

在发布前将关键检查列为必测项。遇到「未覆盖」，应先查缺少的环境、历史版本或配置，再看审批条件。验收业务范围示例见[升级风险复核](upgrade-risk-review.md)。

## 接入隔离测试机

1. 按[设备连接](device-connection.md)核对主机指纹与设备信息。需要持续同步清单时配置[可选 Agent](device-agent.md)，确认配对与快照时间。
2. 使用[预检](device-preflight.md)比对安装版本和依赖。能同步清单或打开终端并不自动授权安装。
3. 准备[依赖安装与整包回退计划](test-plan.md)，保留旧 SPK 和可验证的数据备份。既有组包配置需要调整时，先[预览迁移](lifecycle-migration.md)。
4. 在[流水线验收任务](acceptance-workflow.md)绑定隔离设备与候选，核对允许执行的动作。失败时先保留现场和日志，确认能恢复数据，再考虑重试。
5. 在相同摘要的验收记录中查看实际结果。涉及设备的验证，只能用对应测试机的执行记录证明。

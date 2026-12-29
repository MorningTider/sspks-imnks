# 批量监控与接入评估

[接入示例](../README.md) · [上游接入步骤](../../docs/projects/usage.md) · [公开仓库清单](initial-monitors.json)

这份清单用于演练多仓库的版本检查，部署平台不会自动导入。先核对 NAS 已有的套件和容器，再删掉不需要的条目。设备快照反映上次同步时的 DSM 安装情况，无法列出容器里运行的所有应用。

## 如何复核

1. 在「上游资源 → Git 项目配置 → 批量接入 · 定时检查版本」上传清单，点击「预览清单」。核对仓库、版本来源和分钟数。已接入的仓库将保留原调度。
2. 确认后检查项目是否只有资源来源节点、调度是否启用。各仓库每小时错开十分钟查询正式 Release。首次检测固定候选提交，再读取对应版本的构建声明。遇到请求限额时，先查看[版本查询与限流](../../docs/projects/configuration.md#github-版本查询与限流)，无需重复创建项目。
3. 对照下表检查本次检测结果。表中保留一次检测的标签和提交前缀，后续发行可能改变结果。准备试构建时重新核对完整提交、依赖锁、许可和目标架构。模板代表检测线索，尚未验证编译产物或 DSM 兼容性。

| 项目与检查分钟 | 采样版本和提交前缀 | 检测模板 | 首次试验建议 |
| --- | --- | --- | --- |
| [Czkawka](https://github.com/qarmin/czkawka) · 03 | 12.0.2 · `f9be31f586` | cargo | 选命令行入口。只读挂载有重复文件的样本目录，核对报告和原文件摘要。 |
| [BentoPDF](https://github.com/alam00000/bentopdf) · 13 | v2.8.12 · `f1d685bcf6` | npm、buildkit | 核对静态资源目录，用断网浏览器验证示例 PDF 合并和拆分。检查本地字体和按需下载的资源。 |
| [Paperless-ngx](https://github.com/paperless-ngx/paperless-ngx) · 23 | v3.6.3 · `53e5bf00b0` | python、buildkit | 先用隔离数据库和队列，核对中文 OCR、搜索与重启后的归档记录。 |
| [changedetection.io](https://github.com/dgtlmoon/changedetection.io) · 33 | 0.71.5 · `380a009022` | python、buildkit | 用本地测试页模拟内容变化，检查差异记录，不向外部发通知。 |
| [Firefly III](https://github.com/firefly-iii/firefly-iii) · 43 | v6.7.25 · `37a3ffe413` | npm、composer | 核对 PHP 版本和扩展，在测试库中验证模拟账目、迁移和恢复。 |
| [Mealie](https://github.com/mealie-recipes/mealie) · 53 | v3.33.0 · `43922816a2` | python | 核对前端构建和服务入口，测试菜谱、图片、购物清单的持久化。 |

## 从版本检查转入构建

在项目行打开「接入设置」，逐项核对构建目录、工具、产物路径、启动方式、数据路径和端口。有多个入口时，先选择与 DSM 运行方式相符的入口。Compose 文件只提供依赖线索。先在隔离环境试构建并验证安装、启动、升级、数据保留和卸载。启用完整流水线会立即执行首次运行，保留人工审批可在正式发布前复核结果。

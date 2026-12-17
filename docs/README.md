# 智能 SPK 构建与发布平台方案

本轮实施以[通用 SPK 平台重构计划与执行台账](spk-workflow/refactoring-plan.md)为准。P0 的 [Worker 重构设计](spk-workflow/worker-design.md) 记录模块划分、兼容协议与验收步骤。

[平台配置排查与迁移清单](spk-workflow/configuration-audit.md)列出目前写在代码、部署文件和页面中的参数，说明实际生效范围和迁移顺序。

方案初稿发表于 2026-12-01。当前运行、发布与配置入口见 [运行与部署手册](operations.md)。

## 阅读顺序

1. [需求方案](requirements.md)：目标、范围、使用流程与验收边界。
2. [功能清单](feature-checklist.md)：按阶段列出实施与验收项目。
3. [升级设计方案](architecture.md)：技术架构、构建隔离、AI 配置与旧站迁移。
4. 通用 SPK 流水线的[设计方案](spk-workflow/design.md)、[实现计划](spk-workflow/implementation.md)、[配置方案](spk-workflow/configuration.md)和[使用说明](spk-workflow/usage.md)。

## 本次已对齐的方向

- Java Spring Boot 后端、Vue 3 中文管理后台，JDK 21 + Maven。
- 默认单机部署，平台服务器同时运行构建 Worker，使用 Docker 隔离构建任务；保留远程节点扩展接口。
- 支持人工上传 SPK、从其他第三方 SPK 源导入，以及从源码仓库分析、生成配方、构建、验证与发布。
- DeepSeek、OpenRouter 及其他模型服务通过后台配置接入，不写死供应商、地址、模型或密钥。
- 对新项目使用 AI 辅助适配，成功配方版本化保存；上游更新时优先复用配方。
- 默认人工审核发布，允许按项目显式开启自动发布。

## 待评审的实施建议

- 首期使用 SQLite、本地文件存储和数据库任务队列。PostgreSQL、MySQL 纳入后续「适配多数据源」需求。
- Java 和 Vue 已接管正式套件源及旧 8080 地址。旧 PHP 实现已退役，历史源码与初始化脚本可在 Git 历史中查阅。
- 首批验证 MoviePilot 和一个现有自制套件，补充 Java JAR、预编译二进制等样例验证扩展能力。
- 构建镜像、依赖源、网络代理、资源限制均可配置；不默认执行陌生仓库提供的特权脚本。

## 最新决策入口

[决策记录与评审补充](decisions-and-open-items.md) 汇总所有新增决定和遗漏，历史决策与本轮范围有差异时按[重构台账](spk-workflow/refactoring-plan.md)执行。核心为已有配方的 CI/CD；目标 DS920+（静态固件默认 7.4-90080，可在系统设置调整）；BookOrbit 不自动合并开发；默认同机 Docker Compose 部署，AI 为可选能力。

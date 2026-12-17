# SSPKS-IMNKS

本轮实施以[通用 SPK 平台重构计划与执行台账](docs/spk-workflow/refactoring-plan.md)为准。P0 的 [Worker 重构设计](docs/spk-workflow/worker-design.md) 记录模块划分、兼容协议与验收步骤。

[English](README.en.md) | 简体中文

面向群晖 DSM 7 的自建 SPK 套件源与管理平台。平台使用 Java、Vue 和 SQLite，当前实机验收目标为 DS920+（DSM 7.4-90080）。

- [本地运行、部署和管理接口](docs/operations.md)
- [需求及验收清单](docs/feature-checklist.md)
- [交付及实机验证记录](docs/delivery-plan.md)
- [通用 SPK 流水线设计、配置与使用说明](docs/spk-workflow/design.md)

## 目录

- [server/](server/) 保存 Spring Boot API、任务调度和 SQLite 迁移。
- [web/](web/) 保存 Vue 套件目录和管理后台。
- [worker/](worker/) 领取构建任务、拉取源码、生成 SPK 并回传产物。
- [deploy/](deploy/) 提供容器、systemd 和 Nginx 配置及部署工具。
- [docs/](docs/) 收录需求、架构、部署手册和验收记录。

[`.spk/build.sh`](.spk/build.sh) 用于验证 Worker 对仓库内 SPK 配方入口的兼容性。

项目最初衍生自 [jdel/sspks](https://github.com/jdel/sspks)。历史 PHP 实现可在 Git 历史中查看。许可见 [LICENSE](LICENSE)。

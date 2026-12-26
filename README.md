# SSPKS-IMNKS

**套件工作台 1.0.0** · [发行说明](docs/releases/1.0.0.md) · [后续计划与待办](docs/v1-follow-up.md)

[English](README.en.md) · [文档导航](docs/README.md) · [快速开始](docs/quickstart.md) · [开发计划与进度](docs/roadmap.md) · [故障排查](docs/troubleshooting.md)

SSPKS 是面向群晖 DSM 7 的自建套件源和 SPK 发布平台。管理员可以跟踪上游项目，用流水线构建和校验安装包，审批后发布到网页目录和 DSM 套件中心。已有第三方源也可以按规则聚合，保留原站下载地址。

## 从这里开始

| 目标 | 操作指南 |
| --- | --- |
| 在本机启动服务，注册首个管理员 | [快速开始](docs/quickstart.md) |
| 从 Git 标签或发行附件生成 SPK | [跑通一条流水线](docs/spk-workflow/usage.md) · [节点与调度](docs/spk-workflow/configuration.md) |
| 配置执行构建的机器，准备镜像和依赖 | [Worker 与构建环境](docs/spk-workflow/worker.md) |
| 配置业务读写、跨版本升级和恢复检查 | [流水线自动验收](docs/automatic-acceptance.md) |
| 让群晖看到更新，设置分类、验收和清理 | [发布与版本管理](docs/publishing.md) |
| 接入外部套件目录 | [第三方套件源](docs/sources.md) |
| 部署或升级平台 | [部署与运维](docs/operations.md) · [管理与集成](docs/administration.md) |
| 修改代码或核对某项功能 | [架构、源码与测试](docs/architecture.md) |

## 运行方式

- **平台服务**由 [Spring Boot 后端](server/)和 [Vue 工作台](web/)组成，使用 SQLite 保存业务记录，安装包保存在文件系统。浏览器访问 `/` 查看套件目录，访问 `/#admin` 进入工作台。
- **构建任务**由 [Worker](worker/) 领取并回传产物。仓库内的 [Docker Compose](compose.yaml) 启动平台服务。要执行构建，还需准备执行环境并注册 Worker。
- **群晖套件中心**通过 `/repository` 查询适合本机的版本。部署了[统一 HTTPS 入口](deploy/nginx-platform-https.conf)时也可使用站点根地址。下载链接要能从 NAS 直接访问。

兼容性校验按目标平台、架构和 DSM 版本核对套件声明。具体应用能否启动、升级后数据能否保留，需要在目标机器上验证。[验收源与正式源的适用范围](docs/publishing.md)不同。

## 示例与来源

[Spring Boot 项目](examples/spring-boot/README.md)和[预编译程序](examples/precompiled-binary/README.md)展示两种组包方式。[.spk/build.sh](.spk/build.sh) 是验证 Worker 回传流程的最小测试配方。

项目源自 [jdel/sspks](https://github.com/jdel/sspks)。早期 PHP 实现保留在 Git 历史中。许可见 [LICENSE](LICENSE)。

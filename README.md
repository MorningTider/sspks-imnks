# SSPKS-IMNKS

**套件工作台 1.2.1** · [发行说明](docs/releases/1.2.1.md) · [后续计划与待办](docs/development/v1-follow-up.md)

[English](README.en.md) · [文档导航](docs/README.md) · [快速开始](docs/getting-started/quickstart.md) · [开发计划与进度](docs/development/roadmap.md) · [故障排查](docs/operations/troubleshooting.md)

SSPKS 是面向群晖 DSM 7 的自建套件源和 SPK 发布平台。管理员可以跟踪上游项目，用流水线构建和校验安装包，审批后发布到网页目录和 DSM 套件中心。已有第三方源也可以按规则聚合，保留原站下载地址。

本页对应当前分支。核对正式版功能时，请结合[发行记录](docs/releases/README.md)和目标主机的实际修订。

## 一次构建是怎样完成的

控制台把上游版本、目标架构和项目声明交给平台。平台分析所需工具，固定提交、镜像摘要和构建步骤。调度器检查队列、并发额度和资源，执行机按目标创建 Worker 进程。Worker 领取任务、在隔离环境执行并回传文件。工作台按流程继续组包、验收和审批。发布后，DSM 套件中心才能按兼容性查到该版本。

[整体架构](docs/development/architecture.md) · [流水线与节点设计](docs/development/workflow-design.md) · [调度与准入](docs/development/scheduling-design.md) · [Worker 创建与回收](docs/development/worker-design.md) · [网络与版本目录](docs/operations/network.md) · [接手开发](docs/development/engineering.md)

## 从这里开始

| 目标 | 操作指南 |
| --- | --- |
| 在本机启动服务，注册首个管理员 | [环境选择](docs/getting-started/README.md) · [快速开始](docs/getting-started/quickstart.md) |
| 从 Git 标签或发行附件生成 SPK | [接入方式](docs/projects/README.md) · [跑通一条流水线](docs/projects/usage.md) · [节点与调度](docs/projects/configuration.md) |
| 配置执行构建的机器，准备镜像和依赖 | [Worker 与构建环境](docs/operations/worker.md) · [多实例与扩缩容](docs/operations/resources.md#多主机多实例-worker) |
| 配置业务读写、跨版本升级和恢复检查 | [验收与设备](docs/verification/README.md) · [流水线自动验收](docs/verification/automatic-acceptance.md) |
| 让群晖看到更新，设置分类、验收和清理 | [工作台功能](docs/platform/README.md) · [发布与版本管理](docs/platform/publishing.md) |
| 接入外部套件目录 | [第三方套件源](docs/platform/sources.md) |
| 部署或升级平台 | [部署与运维](docs/operations/README.md) · [预检和交付](docs/operations/operations.md#统一部署入口) |
| 了解技术方案 | [平台架构](docs/development/architecture.md) · [流水线](docs/development/workflow-design.md) · [调度与并发](docs/development/scheduling-design.md) · [Worker 与实例池](docs/development/worker-design.md) |
| 修改代码或核对某项功能 | [开发指南](docs/development/README.md) · [工程规范](AGENTS.md) · [构建与测试](docs/development/architecture.md#构建和测试) |

## 运行方式

- **平台服务**由 [Spring Boot 后端](server/)和 [Vue 工作台](web/)组成，使用 SQLite 保存业务记录，安装包保存在文件系统。浏览器访问 `/` 查看套件目录，访问 `/#admin` 进入工作台。
- **构建任务**由 [Worker](worker/) 领取并回传产物。仓库内的 [Docker Compose](compose.yaml) 启动平台服务。要执行构建，需另配静态 Worker 或受管实例池。受管池按匹配任务和主机资源创建执行进程，允许空闲时回收到零。每个实例一次领取一个任务，总并发另受全局上限约束。
- **群晖套件中心**通过 `/repository` 查询适合本机的版本。部署了[统一 HTTPS 入口](deploy/nginx/nginx-platform-https.conf)时也可使用站点根地址。下载链接要能从 NAS 直接访问。

兼容性校验按目标平台、架构和 DSM 版本核对套件声明。具体应用能否启动、升级后数据能否保留，需要在目标机器上验证。[验收源与正式源的适用范围](docs/platform/publishing.md)不同。

## 部署与验证

[部署入口](deploy/README.md)支持预览、检查、打包和切换服务。在仓库根目录运行 `bash deploy/deploy.sh compose --dry-run` 预览计划。将 `compose` 换成 `macos` 或 `systemd` 可预览已有实例升级。使用 `--check` 检查前置条件，`--package 新目录` 只制作交付物。省略操作参数会在本机执行部署。首次试用建议先按[快速开始](docs/getting-started/quickstart.md)使用独立数据库。

开发时执行 `bash tools/check.sh docs` 检查文档，完整检查用 `bash tools/check.sh all`。代码检查的范围、所需环境与实机验证步骤见[开发指南](docs/development/README.md)。

## 示例与来源

[Spring Boot 项目](examples/spring-boot/README.md)和[预编译程序](examples/precompiled-binary/README.md)展示两种组包方式。[仓库脚本示例](examples/repository-script/README.md)说明怎样用[最小脚本](examples/repository-script/.spk/build.sh)验证 Worker 回传流程。

项目源自 [jdel/sspks](https://github.com/jdel/sspks)。早期 PHP 实现保留在 Git 历史中。许可见 [LICENSE](LICENSE)。

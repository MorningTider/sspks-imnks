# 架构与开发

[文档导航](../README.md) · [开发与验证](README.md) · [开发规范](../../AGENTS.md) · [启动开发环境](../getting-started/quickstart.md) · [历史设计](../archive/README.md)

## 一次发布经过哪些组件

```mermaid
flowchart LR
    Admin["Vue 工作台"] --> API["Spring Boot API"]
    Schedule["项目调度"] --> Flow["流水线"]
    API --> Flow
    Flow --> Queue["构建队列"]
    Worker["Worker"] -->|"领取任务、回传产物"| Queue
    Queue --> Review["校验与审批"]
    Review --> Local["已发布的本地包"]
    Local --> Web["网页目录"]
    Local --> DSM["DSM 目录"]
    External["第三方实时源"] --> DSM
    NAS["群晖套件中心"] -->|"按设备查询"| DSM
    NAS -->|"按目录链接下载"| Host["平台文件或第三方原站"]
```

1. 工作台保存项目、流水线定义和构建修订。手动、定时、Webhook 等入口按已保存配置启动运行。按变化检查的入口可以跳过重复版本。
2. 每次运行保存执行快照。源码路径先固定提交，生成应用归档，再根据组包修订生成安装包。成品 SPK 路径沿用上游包，可直接进入校验。
3. 运行可以包含多个节点和构建任务。Worker 领取任务后按租约回传状态、日志和文件。同一任务重试会产生新的尝试记录。定位失败时同时保留运行 ID、节点和构建任务 ID。
4. 审批使用实际产物及其验证记录。公开发布受套件保护、版本规则和审批结果约束。正式目录按请求参数选择兼容版本，随后合并启用的外部条目。

## 从页面找到实现

前端入口为 [App.vue](../../web/src/App.vue)。`/#admin` 切换到[工作台](../../web/src/pages/AdminPage.vue)，菜单和登录状态在这里维护。后端从 [PlatformApplication](../../server/src/main/java/com/morningtider/spk/PlatformApplication.java) 启动。普通 JSON 接口遵循[统一响应约定](../../AGENTS.md)。

| 范围 | 前端或请求入口 | 后端实现 |
| --- | --- | --- |
| 注册、会话与权限 | [请求封装](../../web/src/api/request.ts) | [auth](../../server/src/main/java/com/morningtider/spk/auth/) |
| 项目、资源和 GitHub 查询 | [上游资源](../../web/src/pages/UpstreamResourcesPage.vue) | [版本服务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GithubUpstreamVersionService.java) · [凭证](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitCredentialServiceImpl.java) |
| 画布、触发和执行 | [流水线](../../web/src/pages/AdminWorkflowPage.vue) · [调度](../../web/src/pages/AdminSchedulesPage.vue) | [图校验](../../server/src/main/java/com/morningtider/spk/upstream/component/UpstreamWorkflowGraph.java) · [调度](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowScheduling.java) · [运行](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowExecution.java) |
| 任务与执行端协议 | [运行监控](../../web/src/pages/AdminWorkflowMonitorPage.vue) · [日志检索](../../web/src/pages/AdminWorkflowLogsPage.vue) | [任务服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildTaskServiceImpl.java) · [Worker 接口](../../server/src/main/java/com/morningtider/spk/build/controller/BuildWorkerController.java) |
| SPK 检查、存储与状态 | [安装包列表](../../web/src/pages/AdminPackagesPage.vue) · [版本详情](../../web/src/components/PackageVersionDialog.vue) | [包存储](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java) · [兼容性](../../server/src/main/java/com/morningtider/spk/artifact/support/DsmCompatibility.java) |
| DSM 目录与保留策略 | [目录入口](../../server/src/main/java/com/morningtider/spk/repository/controller/DsmRepositoryController.java) | [正式源](../../server/src/main/java/com/morningtider/spk/repository/service/impl/DsmRepositoryServiceImpl.java) · [分类](../../server/src/main/java/com/morningtider/spk/repository/dto/DsmCategoryDto.java) · [清理](../../server/src/main/java/com/morningtider/spk/repository/service/impl/RepositoryRetentionServiceImpl.java) |
| 第三方源 | [第三方套件源](../../web/src/components/ExternalCatalogPanel.vue) | [source](../../server/src/main/java/com/morningtider/spk/source/) · [实时读取](../../server/src/main/java/com/morningtider/spk/source/component/LiveDirectoryReader.java) |
| 系统设置与外部集成 | [系统设置](../../web/src/components/PlatformSettingsPanel.vue) | [platform](../../server/src/main/java/com/morningtider/spk/platform/) · [ai](../../server/src/main/java/com/morningtider/spk/ai/) · [mcp](../../server/src/main/java/com/morningtider/spk/mcp/) |

## Worker 模块

- [build-worker.py](../../worker/build-worker.py)调用[执行器](../../worker/sspks/runtime/worker.py)完成预检、领取与执行。[实例池](../../worker/sspks/runtime/sspks_pool.py)按平台指令管理进程，[资源回收](../../worker/sspks/runtime/sspks_reclamation.py)处理退出后的实例目录和容器。[传输](../../worker/sspks/runtime/sspks_transport.py)和[工作区](../../worker/sspks/runtime/sspks_workspace.py)负责通信及临时资源。
- [取源](../../worker/sspks/sources/sspks_sources.py)、[依赖](../../worker/sspks/build/sspks_dependencies.py)、[镜像](../../worker/sspks/sources/sspks_images.py)分别处理输入。[配方](../../worker/sspks/packaging/sspks_recipe.py)与[步骤](../../worker/sspks/build/sspks_steps.py)协调执行。
- [build-application.sh](../../worker/build-application.sh)输出应用归档，[package-spk.py](../../worker/package-spk.py)处理组包入口。[套件元数据和菜单](../../worker/sspks/packaging/sspks_package.py)、[升级钩子](../../worker/sspks/upgrade/sspks_upgrade.py)、[原生运行](../../worker/sspks/packaging/sspks_native.py)和 [Compose](../../worker/sspks/packaging/sspks_compose.py)对应不同的套件行为。
- 变更 Worker 文件或协议时，同步检查 [macOS 交付目录](../../deploy/macos/stage-macos.sh)、[systemd 打包清单](../../deploy/systemd/package-systemd.sh)和[升级脚本](../../deploy/systemd/upgrade-systemd.sh)。平台升级不会改写已经发行的 SPK。

## 数据和配置

默认值见 [application.yaml](../../server/src/main/resources/application.yaml)。SQLite 表结构集中在 [schema.sql](../../server/src/main/resources/db/schema.sql)，自定义 MyBatis 查询放在 [mapper](../../server/src/main/resources/mapper/)。安装包、依赖缓存和镜像归档使用文件系统，数据库保存标识、摘要及状态。

| 要追溯的内容 | 主要数据表 |
| --- | --- |
| 项目配置、上游版本、固定资源 | `upstream_projects`、`upstream_observations`、`spk_upstream_resource_revisions` |
| 检查与补查 | `upstream_workflow_schedules`、`upstream_workflow_schedule_checks`、`upstream_workflow_schedule_retries` |
| 流程与节点 | `upstream_workflows`、`upstream_workflow_runs`、`upstream_workflow_node_runtimes` |
| 构建修订、任务、尝试日志 | `spk_build_pipeline_revisions`、`spk_build_tasks`、`spk_build_attempt_logs` |
| 发布与实机证据 | `spk_artifacts`、`spk_publication_events`、`spk_runtime_checks` |
| DSM 分类、保留策略与升级规则 | `spk_dsm_categories`、`spk_package_retention`、`spk_build_upgrade_policies` |
| 第三方源与解析配置 | `spk_external_sources`、`spk_external_feeds`、`spk_external_feed_adapters` |

表用途和字段含义以中文保存在 SQLite 的 `spk_schema_comments` 表中。表说明的 `column_name` 为空字符串。支持 SQL 查询的数据库工具均可读取。下面的只读查询显示安装包表的说明。

```sql
SELECT column_name, description
FROM spk_schema_comments
WHERE table_name = 'spk_artifacts'
ORDER BY column_name;
```

## 构建和测试

以下命令从仓库根目录执行。后端使用 JDK 21 和 Maven。前端使用 Node.js 22.22 和 npm。Worker 测试使用 Python 3.12、Pillow 和 packaging，建议在虚拟环境中安装。Python 3.9 缺少测试使用的 `contextlib.chdir` 和归档接口。

```sh
mvn -f server/pom.xml test
(cd web && npm ci && npm run typecheck && npm test && npm run build)
worker_venv="$(mktemp -d)"
python3.12 -m venv "$worker_venv"
. "$worker_venv/bin/activate"
python -m pip install Pillow packaging
(cd worker && python -B -m unittest discover -s . -p 'test_*.py')
```

- Maven 的 `package` 阶段也会运行后端测试。Mockito 测试需要允许 JVM 加载测试代理。
- Java 和 Vue 格式检查在 `web/` 中运行 `npm run format:check`。本地开发按[快速开始](../getting-started/quickstart.md)运行。要构建发布包，请查看[部署手册](../operations/operations.md)。
- 自动化测试覆盖代码行为。套件安装、服务启动、升级数据保留和 DSM 推荐展示需要[目标设备验收](../platform/publishing.md#dsm-升级与恢复)。

## 修改功能时同步维护文档

用户能操作的功能写到相应手册。菜单改名时核对[导航](../README.md)和操作步骤。变更默认值时一并核对服务配置、工作台表单和部署模板。设计提案和单次验收记录放在[归档](../archive/README.md)，保留对应版本和日期。

提交前从仓库根目录执行 `python3 -B tools/docs/check-links.py`。它会离线检查当前手册、示例和归档的相对链接、图片及 Markdown 标题锚点。外部站点和产品行为需要另行核对。

# 套件、上游项目与设备的硬编码审计

[开发与验证](README.md) · [自动接入](automatic-build.md) · [实测样本](git-build-matrix.md)

## 结论

标准安装不预选套件。平台按仓库证据选择语言和工具链，按项目修订执行构建，按已保存的策略和部署声明执行验收。要支持新项目，先看[自动接入依据与人工复核](onboarding-review.md)和[验收模板](../verification/templates.md)。原有部署保留自己的附加验收条件，详见[迁移步骤与核对方法](../verification/trusted-bindings.md)。

检查服务端、网页、Worker、部署脚本与发行配置，未发现依据下表六个套件名或其上游仓库选择构建流程的分支。[初始化脚本](../../server/src/main/resources/db/schema.sql)在空库中不预置项目、任务、设备、制品或依赖源顺序。历史部署里的已保存配置仍须单独核对。

发现一处影响新项目的分支假设。原来的[自动接入](../../web/src/components/UpstreamPreview.vue)在远端未返回默认分支时会依次猜测 `main` 和 `master`。现由管理员按需填写回退分支。没有可用版本、默认分支或明确的回退分支时，停止自动选择并提示检查来源。

「流水线版本锁定记录」从 [BuildPipelineMapper.xml](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml) 的 recentToolchains 读取最近 50 个已保存的步骤锁。多个项目共用同一个 BuildKit 客户端时会显示相同工具和摘要。要核对某次任务的编译环境，在「项目构建环境」选择任务，分别看源代码声明、步骤锁、执行镜像和基础镜像。基础镜像声明本身无法证明编译器实际版本。

## 1.3 和 1.4 安装升级时保留的六项历史规则

下表来自[旧版回归样本](../../worker/tests/fixtures/legacy/acceptance-extensions.json)和[迁移契约样本](../../worker/tests/fixtures/legacy/upgrade-contracts.json)。这些文件只用于测试，实际升级从原安装提取声明。管理页按协议列出可编辑参数，审批记录保存在数据库中。下表描述原有检查范围，具体可调项以[受信绑定](../verification/trusted-bindings.md)表单为准。

| 套件标识 | 选用的规则 | 影响范围 |
| --- | --- | --- |
| qBittorrent | queue | WebUI 端口、配置目录、样本和队列操作 |
| siyuan-native | notes | 笔记工作区、业务接口和重启检查 |
| EmbyServerSSPKS | media | 媒体服务接口、认证头和读写检查 |
| MoviePilot | stores | 配置和插件存储的写入与复读，探测时使用 python314 与 Node.js_v22 的路径别名 |
| postgresql18 | database | 指定运行用户和数据库验证步骤 |
| bookorbit-native | drizzle-postgres | 指定源码归档、迁移目录、数据库名、升级策略、回执和 postgresql18>=18.6-10020 |

## 新增项目时的可配置项

同一类项目可共享[语言识别与工具规则](automatic-build.md#管理识别规则和新增编译工具)，在环境预设中锁定编译镜像和工具版本。独立验收能力通过[组合多个固定版本](../verification/templates.md#组合多个固定版本)复用。项目脚本、镜像、探测入口、数据库和升级预期应在相应配置中维护。发行包继续提供固定的执行协议、摘要校验和隔离限制。

## 其他固定约束

| 类别 | 位置和实际影响 |
| --- | --- |
| 机型 | [自动接入和发布目标](../platform/device-targets.md)从设备清单读取。[兼容旧目标的代码](../../server/src/main/java/com/morningtider/spk/artifact/support/DsmTarget.java)为未指定目标的旧接口、历史证据和已有审批保留 DS920+ 与 geminilake。[供源核验脚本](../../deploy/tools/verify-dsm-source.py)也沿用此默认值，其他设备须指定 `--unique` 和 `--arch`。 |
| DSM 服务依赖 | [Compose 策略](../../server/src/main/resources/compose-policy.json)是前端生成、校验、提示和[后端修订检查](../../server/src/main/java/com/morningtider/spk/build/support/ComposePolicy.java)的共同来源。每个项目须恰好声明一次 `>=` 下限，可以比策略更高。调整策略时同步打包平台与 Web，核对 `DsmPublishingFlowTest`、`containerRecipes.test.mjs` 和 `packageInfoValidation.test.mjs`。既有已审批配方的 INFO 保持原样。 |
| 来源服务 | [监测清单导入](../../deploy/common/check-release.py)及[监测项目创建](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)按[来源协议](../projects/git-forges.md)读取 GitHub、GitLab、Gitee、Forgejo 及通用 Git。非 GitHub 仓库须预先授权，通用 Git 按稳定标签选版，不能获取原生发行附件。自动依赖按生态核对公共仓库、版本和摘要，例如 Cargo 的 crates.io 索引。不能凭一个新 Git 地址让平台信任任意下载站。 |
| 工具 | [Worker 探测命令](../../worker/sspks/build/sspks_environment.py)与[工具别名](../../worker/sspks/build/sspks_catalog.py)限定内置工具名。新增内置工具时同步调整[项目环境表单](../../web/src/components/ProjectEnvironmentPolicy.vue)与[后端校验](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildEnvironmentServiceImpl.java)。项目所需的具体版本由声明和授权策略决定。 |
| 依赖源 | [生态目录](../../worker/sspks/config/dependency-sources.json)提供官方源和镜像选项。[连通性和内容检测](../../server/src/main/java/com/morningtider/spk/platform/component/DependencySamples.java)固定使用已知样本的路径、版本和校验值。实际构建按项目锁文件取依赖，检测样本的版本不参与选版。 |
| 验收环境 | [通用验收入口](../../worker/sspks/acceptance/sspks_accept_sandbox.py)按验收目标读取受信的 [`acceptance-runners.json`](../verification/automatic-acceptance.md#按目标架构选择通用验收镜像) 或已批准的扩展镜像。保留既有 AMD64 默认值。ARM64 需要对应平台的受信摘要，缺少配置时停止。通用 Python 镜像和[临时依赖服务](../../worker/sspks/acceptance/sspks_accept_services.py)缺少本地镜像时由 Docker 引擎拉取官方仓库引用，需单独确认引擎网络。 |

## 如何复查

在仓库根目录执行 `python3 -B -m unittest deploy.tests.test_worker_generic`。[回归检查](../../deploy/tests/test_worker_generic.py)覆盖以下范围。

- 检查已知套件名、常见的项目与仓库字面量比较、分支、组织、设备标识、路径匹配和 SQL 条件，包括跨行比较。项目名可用于测试、独立样例和历史说明。
- 核对两份标准声明为空。在 SQLite 内存库执行初始化，写入两个不同路径和版本来源的合成项目，再执行初始化，验证项目原样保留。
- 将网页和后端的内置工具清单分别与 Worker 的探测命令和别名比对，确认别名均能找到实际命令。

[持续集成](../../.github/workflows/project-boundary.yml)还覆盖新安装、连续两次迁移、声明损坏、扩展冲突和陌生项目标识。核对变更时，应使用不同项目标识、目录和参数，确认平台按同一协议处理。测试不能穷举动态拼接、数据库中的历史脚本、现场参数或运维追加项。发行时仍需核对交付物和实际加载结果。

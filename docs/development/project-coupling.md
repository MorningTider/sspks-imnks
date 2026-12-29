# 哪些规则仍与具体套件、服务或机型绑定

[开发与验证](README.md) · [自动接入](automatic-build.md) · [实测样本](git-build-matrix.md)

## 结论

标准安装不预选套件。平台按仓库证据选择语言和工具链，按项目修订执行构建，按已保存的策略和部署声明执行验收。要支持新项目，先看[自动接入依据与人工复核](onboarding-review.md)和[验收模板](../verification/templates.md)。原有部署保留自己的附加验收条件，详见[迁移步骤与核对方法](../verification/trusted-bindings.md)。

「构建环境 → 工具目录 → 流水线版本锁定记录」从 [BuildPipelineMapper.xml](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml) 的 recentToolchains 读取最近 50 个已保存的步骤锁。多个项目共用同一个 BuildKit 客户端时会显示相同工具和摘要。要核对某次任务的编译环境，在「项目构建环境」选择任务，分别看源代码声明、步骤锁、执行镜像和基础镜像。基础镜像声明本身无法证明编译器实际版本。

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
| 机型 | [自动接入和发布目标](../platform/device-targets.md)从设备清单读取。另见[按已同步设备选择机型](../verification/device-targets.md)，用于流水线校验、供源预览、回退和第三方目录查询。未指定目标的旧接口、历史证据和已有审批仍保留 DS920+ 与 geminilake 的兼容条件。 |
| DSM 服务依赖 | [Compose 策略](../../server/src/main/resources/compose-policy.json)是前端生成、校验、提示和[后端修订检查](../../server/src/main/java/com/morningtider/spk/build/support/ComposePolicy.java)的共同来源。每个项目须恰好声明一次 `>=` 下限，可以比策略更高。调整策略时同步打包平台与 Web，核对 `DsmPublishingFlowTest`、`containerRecipes.test.mjs` 和 `packageInfoValidation.test.mjs`。既有已审批配方的 INFO 保持原样。 |
| 来源服务 | [监测清单导入](../../deploy/common/check-release.py)及[监测项目创建](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)按[来源协议](../projects/git-forges.md)读取 GitHub、GitLab、Gitee、Forgejo 及通用 Git。非 GitHub 仓库须预先授权，通用 Git 按稳定标签选版，不能获取原生发行附件。自动依赖按生态核对公共仓库、版本和摘要，例如 Cargo 的 crates.io 索引。不能凭一个新 Git 地址让平台信任任意下载站。 |
| 验收环境 | [通用验收入口](../../worker/sspks/acceptance/sspks_accept_sandbox.py)按验收目标读取受信的 [`acceptance-runners.json`](../verification/automatic-acceptance.md#按目标架构选择通用验收镜像) 或已批准的扩展镜像。保留既有 AMD64 默认值。ARM64 需要对应平台的受信摘要，缺少配置时停止。 |

## 如何复查

在仓库根目录执行 `python3 -B -m unittest deploy.tests.test_worker_generic`。检查服务端生产资源、网页源码、Worker、部署目录和 Compose，单独断言两份标准声明为空。检查已知名称和常见的包名、服务名、项目与仓库字面量比较、集合判断、分支、仓库路径匹配和 SQL 条件。项目名可用于测试、独立样例和历史说明。

[持续集成](../../.github/workflows/project-boundary.yml)还覆盖新安装、连续两次迁移、声明损坏、扩展冲突和陌生项目标识。核对变更时，应使用不同项目标识、目录和参数，确认平台按同一协议处理。测试不能穷举动态拼接、数据库中的历史脚本、现场参数或运维追加项。发行时仍需核对交付物和实际加载结果。

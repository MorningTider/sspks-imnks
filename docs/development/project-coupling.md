# 哪些规则仍与具体套件、服务或机型绑定

[开发与验证](README.md) · [自动接入](automatic-build.md) · [实测样本](git-build-matrix.md)

## 结论

1.4 候选代码中仍有 **5 份指定套件的业务验收绑定和 1 份升级绑定**。它们以可信 JSON 随平台和 Worker 一起发行。自动分析、工具链匹配和 Worker 通用编译路径中，未查到按这六个项目的名字选择编译器或镜像的分支。用户自己在项目修订里保存的固定镜像或脚本也能影响编译，需按具体修订核对。

「构建环境 → 工具目录 → 流水线版本锁定记录」从 [BuildPipelineMapper.xml](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml) 的 recentToolchains 读取最近 50 个已保存的步骤锁。多个项目共用同一个 BuildKit 客户端时会显示相同工具和摘要。要核对某次任务的编译环境，在「项目构建环境」选择任务，分别看源代码声明、步骤锁、执行镜像和基础镜像。基础镜像声明本身无法证明编译器实际版本。

## 六个内置例外

在 [acceptance-extensions.json](../../worker/sspks/config/acceptance-extensions.json) 查 bindings 对应的检查，在 [upgrade-contracts.json](../../worker/sspks/config/upgrade-contracts.json) 查升级条件。

| 套件标识 | 选用的规则 | 影响范围 |
| --- | --- | --- |
| qBittorrent | queue | WebUI 端口、配置目录、样本和队列操作 |
| siyuan-native | notes | 笔记工作区、业务接口和重启检查 |
| EmbyServerSSPKS | media | 媒体服务接口、认证头和读写检查 |
| MoviePilot | stores | 配置和插件存储的写入与复读，探测时使用 python314 与 Node.js_v22 的路径别名 |
| postgresql18 | database | 指定运行用户和数据库验证步骤 |
| bookorbit-native | drizzle-postgres | 指定源码归档、迁移目录、数据库名、升级策略、回执和 postgresql18>=18.6-10020 |

[Worker 配置合并](../../worker/sspks/config/registry.py)和[服务端启动检查](../../server/src/main/java/com/morningtider/spk/artifact/component/UpgradeDeclarations.java)只允许从受信目录追加规则。删除唯一的升级契约将触发启动校验失败。直接删掉业务绑定也会让存量项目失去附加检查。本次保留全部六项。新项目优先使用[工作台验收策略](../verification/automatic-acceptance.md)和可复用节点，普通构建无需登记包名。

若后续迁移，先给每个旧项目保存带版本的受信规则，核对旧版与升级版在相同输入下的检查项和失败结果。旧任务按原版本回放。兼容读取、审批、回滚与缺失配置时的阻断都通过后，再将这六项移出默认发行包。上游提交和构建脚本不能自行降低验收条件。

## 其他固定约束

| 类别 | 位置和实际影响 |
| --- | --- |
| 机型 | [DsmTarget.DEFAULT](../../server/src/main/java/com/morningtider/spk/artifact/support/DsmTarget.java) 固定 DS920+ 和 geminilake。[健康和目标接口](../../server/src/main/java/com/morningtider/spk/platform/controller/PlatformController.java)也返回这个型号。[现有供源回退](../../server/src/main/java/com/morningtider/spk/device/service/impl/DeviceSupplyServiceImpl.java)及[日志验证工具](../../deploy/tools/verify-dsm-source.py)仍有机型限制。按已同步设备选择构建目标与默认回退是两条路径。 |
| DSM 服务依赖 | [Compose 修订检查](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildPipelineServiceImpl.java)原来按整串文本匹配 ContainerManager。现在按依赖语义检查，允许更高的最低版本，仍要求唯一的同名依赖及最低构建号 1432。 |
| 来源服务 | [监测清单导入](../../deploy/common/check-release.py)及[监测项目创建](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowDefinitions.java)限制 GitHub 来源。自动依赖按生态核对公共仓库、版本和摘要，例如 Cargo 的 crates.io 索引。不能凭一个新 Git 地址让平台信任任意下载站。 |
| 验收环境 | [业务探测器](../../worker/sspks/acceptance/sspks_app_probe.py)有固定的默认执行镜像摘要。其他架构要在受信配置中指定合适的 runnerImage。它只影响验收。 |

## 发行包里的项目名从哪里来

对 1.4 候选的 macOS 目录和 systemd 归档分别校验清单，逐一比较同版平台 JAR、Worker 和 Web 文件。解开嵌套包后另查 1,439 个 JAR 应用条目和 63 个网页文件。六项绑定出现在两份 JSON 中，服务端与 Worker 各带一份。业务检查还有固定的探测端口、路径和数据库版本。[升级演练](../../worker/sspks/upgrade/verify_schema_upgrade.py)使用 PostgreSQL 协议，换成其他数据库需要相应的验证能力。

另有三处名称只用于示例。[参数字典](../../server/src/main/resources/db/schema.sql)在 example 字段展示 `Node.js_v22:python314:ffmpeg8>=8.1.2-3`，[目录表单](../../web/src/components/WorkflowCatalogFields.vue)的占位文字和[依赖格式提示](../../web/src/utils/packageInfoValidation.ts)举例使用 ffmpeg8。示例不会自动写入套件依赖。若发布被 Node.js_v22 拦截，要核对实际生成的 SPK 中 INFO 的 install_dep_packages 及目标设备可见的依赖目录。

## 如何复查

在仓库根目录执行 `python3 -B -m unittest deploy.tests.test_worker_generic`。检查覆盖服务端生产资源、网页源码、Worker、部署目录和 Compose，单独核对六项声明。测试扫描已知名称和常见的包名、服务名、项目与仓库字面量比较，也会检查集合判断、仓库路径后缀和 SQL 条件。增加绑定需显式复核。测试、示例、说明文档中的项目名不参与执行判断。

这是对当前仓库和本地构建产物的静态核查。正则扫描无法穷举动态拼接、数据库内保存的历史脚本、现场环境变量或外部追加配置。未连接生产 Mac 或 NAS 核查现场数据。

# SSPKS 工作台手册

[项目首页](../README.md) · [English](../README.en.md) · [本机试用](getting-started/quickstart.md) · [排查故障](operations/troubleshooting.md) · [按工作台菜单查找](#按工作台菜单查找)

第一次使用建议依次完成「启动工作台 → 选择接入方式 → 创建候选包 → 验收 → 发布」。已经部署的实例可以直接按任务跳转。

| 现在要做什么 | 先看这篇 | 在哪里确认结果 |
| --- | --- | --- |
| 首次试用，决定需要哪些机器 | [起步与环境选择](getting-started/README.md) | 健康接口、管理员登录、空目录响应 |
| 接入仓库、现成 SPK 或应用归档 | [接入项目与配置流水线](projects/README.md) | 运行详情中的固定输入、修订和文件摘要 |
| 核对应用启动、升级与数据恢复 | [验收与设备](verification/README.md) | 验收报告、历史版本、设备记录 |
| 管理签名、审批、渠道和套件源 | [工作台功能与发布](platform/README.md) | 审批记录、目标机型的目录与下载结果 |
| 部署平台、管理 Worker、备份或排障 | [部署与运维](operations/README.md) | 健康检查、实例心跳和恢复演练结果 |
| 修改代码、追踪计划或运行回归 | [开发与验证](development/README.md) | 模块测试、发行清单与验收证据 |
| 准备发版或核对过去的结论 | [发行与升级](releases/README.md) · [历史档案](archive/README.md) | 提交号、版本说明和当时的验证范围 |

## 第一次接手平台

| 阅读顺序 | 看完后可以回答 |
| --- | --- |
| 1. [从一次运行理解工程](development/engineering.md) | 项目、修订、运行、任务和 Worker 分别是什么，如何定位同一次执行 |
| 2. [平台架构和模块职责](development/architecture.md) | 浏览器、服务、数据库、执行机、设备和套件源怎样协作 |
| 3. [流水线节点](development/workflow-design.md)与[调度](development/scheduling-design.md) | 谁推进节点，哪里会等待、重试或去重 |
| 4. [Worker 设计](development/worker-design.md)与[资源配置](operations/resources.md) | 何时创建进程，何时阻止扩容，缩容后如何确认资源释放 |
| 5. [自动构建](development/automatic-build.md)与[网络和目录](operations/network.md) | 怎样识别工具、核验镜像和处理断网 |
| 6. [工程规范](../AGENTS.md)与[版本升级](releases/1.3.0.md) | 改哪几层、如何回归和怎样回切 |

技术文档中的流程图和时序图使用 Mermaid。GitHub 可直接查看，离线阅读可使用支持 Mermaid 的 Markdown 预览器。每张图旁的表格和文字说明包含状态判定条件。

## 按输入选择路径

> 首次启用来源策略时，默认只允许流水线构建。已有实例升级前请检查直接导入、手工上传和回退流程，详见[来源策略](platform/source-policy.md)。

第一次使用时，先启动平台并注册管理员。接下来按套件来源选一条路径。

| 你手上的材料 | 下一步 | 可核对的结果 |
| --- | --- | --- |
| Git 仓库或应用归档 | [构建并发布首个版本](projects/usage.md) | 构建输出应用归档，组包输出 SPK，审批后发布 |
| 上游已打好的 SPK | [选择成品路径](projects/usage.md#选择接入方式) | 保留上游文件，按 ID 和摘要校验 |
| 其他站点的套件目录 | [预览、聚合或导入](platform/sources.md) | 聚合使用原站链接，导入会在本地生成草稿 |
| 已在平台上的安装包 | [管理版本、分类与供源](platform/publishing.md) | 网页目录、目标机型查询和实际下载分别可查 |

## 按工作台菜单查找

侧栏分成「工作台」和「设置」。在工作台处理项目、构建资源、监控、验收和发布。在设置里维护网络、构建、发布、通知、AI 和账号。可在顶部输入关键词查找入口，只有一个匹配项时按回车即可打开。管理员可以用 `/?section=dependencySources#admin` 直达依赖源，成员仍按现有授权访问。

| 菜单组 | 工作台入口 | 使用说明 |
| --- | --- | --- |
| 套件发布 | 安装包列表、发布审批、上传安装包 | [保留流水线限制并上传新草稿](platform/source-policy.md#保留流水线限制并上传新草稿) · [发布状态、验收、回退和保留策略](platform/publishing.md) |
| 套件发布 | 发布渠道 | [按设备或组分配渠道与回退](platform/release-channels.md) |
| 套件发布 | 安装包来源策略、版本详情 | [来源与白名单](platform/source-policy.md) · [逐包审核可信导入](platform/trusted-import.md) · [比较两个 SPK](platform/artifact-diff.md) |
| 项目与流水线 | 多架构组包、运行依赖 | [多架构统一发布](platform/multi-architecture.md) · [发布前依赖检查](platform/dependency-availability.md) · [测试机安装计划和回退](verification/test-plan.md) |
| 设备与验收 | 验收任务 | [流水线实机验收和审批](verification/acceptance-workflow.md) · [隔离测试机执行器](verification/nas-execution.md) · [菜单可见性](verification/menu-verification.md) |
| 设备与验收 | 群晖服务器 → 服务器详情 | [设备连接与同步](verification/device-connection.md) · [Agent 一键配置与手动配对](verification/device-agent.md) · [检查和升级采集脚本](verification/device-agent.md#更新监控采集脚本) · [套件清单、预检和命令行](verification/device-preflight.md) |
| 项目与流水线 | 生成正式 SPK | [生命周期、健康检查与失败恢复](verification/lifecycle.md) · [迁移已有组包修订](verification/lifecycle-migration.md) · [声明式数据库升级验收](verification/schema-verification.md) · [四个项目的升级风险](verification/upgrade-risk-review.md) |
| 套件发布 | 第三方套件源 | [标准目录、JSON 和 HTML 解析](platform/sources.md) · [健康检查](platform/feed-health.md) |
| 项目与流水线 | 流水线模板、导入导出 | [复用模板和迁移配置](projects/workflow-library.md) · [Git 导入、同步与冲突处理](projects/workflow-git.md) |
| 项目与流水线 | 上游资源、流水线编排、待我审批 | [接入、连线和审批](projects/usage.md) |
| 项目与流水线 | 调度任务 | [凭证与触发规则](projects/configuration.md) |
| 运行监控 | 流水线运行监控、日志检索、构建任务记录、平台事件 | [分阶段排障](operations/troubleshooting.md) |
| 构建资源 | 工具目录、项目构建环境、镜像缓存、Docker 资源、依赖归档 | [工具匹配与自动复核](development/automatic-build.md) · [来源授权与离线复用](operations/network.md) |
| 网络与下载 | 服务连接与代理、Git 凭证 | [按服务测试和切换出口](operations/network.md) |
| 网络与下载 | 依赖源 | [维护镜像、代理、备用顺序和检测超时](operations/dependency-sources.md) |
| 网络与下载 | 源码与依赖获取、锁文件镜像与时限 | [获取策略与缓存](operations/resources.md) · [构建前准备依赖](operations/automatic-dependencies.md) |
| 运行监控 | Worker 节点 | [实例状态和用量](operations/monitoring.md) |
| 构建配置 | Worker 与队列 | [实例池与扩缩容](operations/resources.md#上线核验与日常调整) · [架构和能力匹配](operations/worker-architecture.md) |
| 发布配置 | 校验与发布保护、保留与归档 | [自动验收](verification/automatic-acceptance.md) · [审批与发布](projects/configuration.md#兼容性和审批) |
| 发布配置 | 套件签名 | [启用平台签名、补签历史包、轮换证书和离线验签](platform/artifact-signing.md) |
| 系统管理 | 成员授权 | [项目成员和测试设备权限](projects/project-access.md) |
| AI 配置 | 模型服务、MCP 服务、MCP 接入令牌、Skill | [模型和外部工具](platform/administration.md) · [AI 修复试构建](projects/recipe-replay.md) |
| 运行监控 | 平台服务器监控 | [页面刷新与主机、进程和设备监控](operations/monitoring.md) |
| 构建配置 | 目录与上传设置、环境预设、语言与工具规则 | [管理镜像站和八项运行参数](operations/runtime-settings.md) |
| 构建资源 | 资源与存储 | [用量统计、告警和清理预览](operations/storage.md) |
| 通知与告警 | 通知配置、告警与通知重试 | [告警设置](operations/monitoring.md) |
| 系统管理 | 账号设置、账号审计、部署信息 | [权限、配置和通知](platform/administration.md) |

## 按维护工作查找

- [平台备份与恢复演练](operations/platform-backup.md)说明命令行、定时任务、隔离演练和本机恢复页面。
- [数据库备份与隔离恢复](verification/database-lifecycle.md)说明如何核验升级前后的表和记录。
- [内外网下载分流](platform/download-routing.md)说明网段、代理和分段下载验证。
- [平台部署与升级](operations/operations.md)涵盖 Compose、Linux systemd、已安装的 macOS 实例和旧站迁移。
- [按目标架构分配 Worker](operations/worker-architecture.md)说明任务领取、镜像准备和 ARM64 节点的配置。
- [源码与依赖获取](operations/resources.md)说明版本检查、分批重试、脚本固定输入和多主机、多实例配置。
- [Worker 与构建环境](operations/worker.md)涵盖执行端注册、镜像、离线依赖和 BuildKit。

## 按技术设计查找

| 要解释的现象 | 对应设计 |
| --- | --- |
| Worker 已经上传文件，为什么 DSM 还看不到版本 | [平台架构、入库和发布](development/architecture.md) |
| 手动上传包怎样取得单独授权，哪些变化会使凭据失效 | [可信导入的授权与复核](development/architecture.md#可信导入的授权与复核) |
| 流程已经修改，为什么原运行继续使用旧配置 | [流水线快照、节点条件与重试](development/workflow-design.md) |
| 同一标签被跳过，或两个不同标签同时构建 | [定时检查、去重、补试与并发](development/scheduling-design.md) |
| 队列有任务而实例数没有增加，或任务完成后暂未缩容 | [Worker 资源决策与进程回收](development/worker-design.md) |

修改实现前，请按[开发手册](development/README.md)定位负责模块，核对[工程规范](../AGENTS.md)和相应测试。

## 修改后什么时候生效

| 修改内容 | 何时能看到变化 |
| --- | --- |
| 在已登记的出口间切换 | 保存后的新请求或新租约。进行中的任务保持原输入 |
| 更换工具版本目录 | 验证并启用后，下一次预览按新来源查询。历史锁保留 |
| 修改常驻数量 | 平台保存修订后，池管理器在同步时执行。缩容要等待忙碌实例排空，监控采样可能晚于进程变化 |
| 项目触发时间 | 保存后查看「调度任务」的下次执行时间 |
| 流水线步骤或连线 | 保存后启动新运行。已有运行保留当时的快照 |
| 构建镜像、依赖或组包脚本 | 将新配置写入修订，审批并绑定到流程后重新构建 |
| DSM 分类和目录补充署名 | 保存后刷新套件目录，无需重打 SPK |
| DSM 主菜单、套件启动和升级备份 | 由平台构建并发布新版本，NAS 安装该版本后生效 |

## 三种清理分别在哪里设置

| 要处理的文件 | 触发条件 | 设置位置 |
| --- | --- | --- |
| NAS 上由套件创建的升级备份 | 新包安装后，服务启动且检查通过 | [组包节点的启停与升级](platform/publishing.md#在-dsm-升级后自动清理备份) |
| 平台已发布的历史 SPK | 到达该套件的每日清理时间 | [安装包列表的清理策略](platform/publishing.md#保留最新版本和历史版本) |
| 平台长期不用的草稿 | 先归档，恢复期满后管理员可清理 | [保留与归档](platform/administration.md#系统设置) |

项目入口的定时检查单独控制[何时查询上游](projects/configuration.md#定时触发)。它不会改变以上三种清理规则。

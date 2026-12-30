# SSPKS 四阶段开发计划与验收清单

[项目首页](../../README.md) · [当前使用手册](../README.md) · [开发与验证](README.md) · [架构与代码入口](architecture.md) · [完成记录](#完成记录)

这份清单从 `db3b8d5` 的代码开始跟踪。目标是让管理员能在工作台配置群晖、排查套件问题，并把上游检测、构建、实机验收、发布和恢复串起来。当前可用功能见[使用手册](../README.md)。

后续优先开发的[通用构建自动化](automatic-build.md)单独列出七个阶段、实测范围、设备界面和两条失败流水线的处理记录。

## 本次交付目标

完成下列四阶段 35 项范围内的本地开发、回归和文档。下表把已识别的十处缺口映射到原编号，单独检查本地证据，不增加原计划的分母。B08、B09、C02、C04 保留现场验收状态。生产 NAS 保持只读。后续部署和存量配置切换记录在下方，实机验证单独跟踪。

### 本地验收清单

- [x] **F01　套件回退（B09、C03）。** 校验旧包和基线，失败后按授权回装、恢复多目录并复核。数据库单独恢复验证，无法安全恢复时保留现场。
- [x] **F02　数据库备份与恢复（B09、C01）。** SQLite、PostgreSQL 和 MySQL 的一致备份、校验和隔离恢复。
- [x] **F03　验收证据（B08）。** 表和记录保留检查，区分 DSM 菜单注册与用户实际可见性。
- [x] **F04　依赖处理（C08）。** 生成可审查的依赖顺序，按授权安装、升级，异常时逆序回退。
- [x] **F05　测试机 Agent（B06、B07）。** 独立授权后在测试机执行验收和回传，保留默认只读模式与互斥。
- [x] **F06　灰度保护（A05）。** 设备身份绑定、异常阈值和暂停或回退供源。
- [x] **F07　AI 修复验证（D09）。** 覆盖 Compose、BuildKit 和独立脚本，保留隔离与审批。
- [x] **F08　可视化灾备（A07）。** 选择备份、预览、演练、确认切换、验证和失败回切。
- [x] **F09　第三方源下载（D07）。** 经过授权和配额限制的完整下载巡检，记录校验结果。
- [x] **F10　工作台 Git 同步（D02）。** 预览、拉取、授权写入和冲突保护。

## 开发顺序

四个功能板块按用途分组，四个交付阶段按依赖排序。每个任务只有一个复选框，跨板块工作引用同一编号。

| 阶段 | 任务编号，按实施顺序排列 | 交付时应能完成的操作 |
| --- | --- | --- |
| 1　通用生命周期、来源管控与升级预检 | C00、C01、C03、C02、A03、A01–A02 | 按项目限制 SPK 来源，配置生命周期和检查规则，用测试数据验证升级冲突、备份与清理 |
| 2　群晖接入、命令行与自动化验收 | B01–B03、B05、B04、B06、C04、B07–B10 | 添加 NAS、同步清单、按授权打开命令行，在测试机升级并核对成功和失败两种结果 |
| 3　多架构构建与分批发布 | C05–C08、A04–A05 | 同一版本产出两种架构的包，按机型验证，先给测试组供源，异常时停止扩大范围 |
| 4　复用、恢复和运营 | A06–A07、D06、D02、D01、D03–D05、D07–D09 | 从备份恢复平台，把流程迁移到另一实例，验证授权、签名、下载分流与故障处理 |

**当前进度**　第一阶段 6/7 · 第二阶段 8/11 · 第三阶段 6/6 · 第四阶段 11/11 · 合计 31/35 · 本地原任务 31/31 · 本地补充验收 10/10 · 现场验收 0/4

### 设备、预检与验收共用的数据

第一阶段一起设计这三项。预检输入包括设备快照、已安装套件、候选包摘要和生命周期配置修订。每条检查记录检查对象、期望值、实际值、通过或失败原因和采集时间。信息缺失或过期时标为未知，必要检查未通过时停止自动升级。第一阶段用固定样本验证，第二阶段接入实时采集，安装前重新检查，防止端口、容量或已安装版本变化。

设备详情按套件 ID 展示套件名称、已安装版本、平台匹配版本、运行状态和预检结果。选择异常项可查看原因和最近一次验收记录。设备快照、预检报告和验收记录共用设备标识、套件 ID 和候选包摘要，避免同名套件混淆。

### 进度规则

- 实现、测试、操作说明齐全后，把该项从 `[ ]` 改为 `[x]`，在文末登记变更和验证证据。需要实机的项目须写明机型、系统版本和验收结果。
- 已编码但未验证、缺少测试机、等待依赖时保留空框，在「进行中与阻塞」记录原因。发现回归时重新打开对应编号。
- 更新勾选框和证据后运行 `python3 -B tools/docs/roadmap-progress.py --update`，同步阶段和总进度。省略 `--update` 时只检查编号、完成记录和进度。
- 本地交付前运行 `python3 -B tools/docs/roadmap-progress.py --check-local`。原 35 项中可在本地结项的 31 项和 F01–F10 都须有勾选及唯一证据行。现场四项的本地验证记录见[进行中与阻塞](#进行中与阻塞)。该命令检查清单一致性，回归测试需单独执行。
- 代码完成、线上部署、NAS 实际升级分别记录。验收优先使用隔离环境。生产设备默认只读，沿用由设备管理员决定何时更新的方式。

## 一、优先级最高的功能

设备管理和自动化验收的完整任务在[第二板块](#二群晖设备管理与自动化验收)。通用生命周期和各架构的实现见[第三板块](#三完善通用-spk-构建能力)。

### 安装包来源与升级预检

- [x] **A01　记录可追溯的安装包来源。** 分开记录来源和触发方式。手动触发、定时触发可指向同一流水线。平台组包、上游成品、第三方导入和本地上传能追溯到各自来源。重复提交相同文件不能覆盖原始记录，历史来源无法确认时明确显示。
- [x] **A02　强制执行发布来源策略。** 平台可禁用手动上传，项目和套件 ID 可限定允许的流程和产物类型。工作台、管理 API、批量操作、自动导入、重新发布及回退都检查规则。来源受限时，先上传再由流程选择旧包也不能取得平台构建资格。授权流水线的 Worker 回传和人工审批仍可用。
- [x] **A03　升级前检查。** 在组包配置和目标设备分别检查可提前判断的条件。核对套件 ID、旧版升级路径、端口占用、冲突套件、依赖、空间、数据目录和权限。区分本套件旧进程与其他应用占用。用两个同名 Emby、同 ID 正常升级、空间不足三种场景验收。设备信息不足须显示未知。

### 发布渠道与灰度

- [x] **A04　开发、测试与稳定渠道。** 各渠道独立选择版本和可见范围。同一份已验证的 SPK 用原摘要晋级。未加入测试的客户端只获取稳定版，开发包不进入公开目录。
- [x] **A05　按设备分批发布。** 按设备或设备组生成可撤销的订阅配置，先预览各组能看到的版本。支持小范围验证、扩大范围、暂停和回退供源。两台同型号的设备可分别收到不同版本。回退某一组不影响其他组，也不宣称已恢复设备数据。

### 平台备份与恢复

- [x] **A06　平台自动备份。** 支持手动和定时备份，包含一致的 SQLite 副本、平台配置、项目和流程修订、凭证密文、制品及校验清单。可设置目标、保留份数和失败通知。解密所需主密钥单独保管。备份失败时保留上次有效副本。
- [x] **A07　恢复预览与演练。** 在隔离目录核验清单、容量、版本和密钥，损坏或缺件时停止。恢复时先暂停调度、Webhooks 和设备写入。验证登录、解密、修订、SPK 摘要与目录下载，再记录结果。恢复演练不得向生产环境发布或发起升级。

## 二、群晖设备管理与自动化验收

### 设备配置和命令行页面

工作台的「设备管理」支持登记群晖服务器、同步清单和进入命令行。命令行使用已保存的 SSH 连接，需独立授权。也可只用 Agent 上报清单。自动验收节点已支持测试设备授权和复核，真实 DSM 安装验证见 B08、B09。构建机、平台部署机与 NAS 分开管理凭证。

- [x] **B01　配置多台群晖。** 可新增、编辑、停用和删除。保存设备名称、环境、分组、内网与备用地址、SSH 端口、账号、认证方式和连接时限。支持密码和私钥，敏感值加密保存，编辑时支持保留、替换和清除。重启后配置仍有效，列表和导出不返回密钥。
- [x] **B02　测试连接及确认身份。** 显示实际连接地址、耗时和主机指纹。首次连接由管理员核对指纹，切换地址仍校验同一设备。分别提示连接超时、主机身份变更、认证失败和权限不足。连接测试不安装软件、不修改 NAS 配置。
- [x] **B03　同步设备和套件清单。** 手动刷新或按周期采集型号、架构、DSM 完整版本、空间、套件 ID、版本、运行状态及端口。按设备和套件 ID 对照平台可用版本。离线时保留上次采集时间，不把过期信息显示成实时状态。
- [x] **B04　提供交互式命令行。** 从服务器列表进入目标设备详情，点击「命令行」在新标签页授权连接。持续显示设备名、环境、账号和连接状态。支持命令输入、实时输出、中文、全屏、中断、断开和重新授权。用无副作用的命令验证输出、连续会话和退出。
- [x] **B05　控制终端权限与会话。** 设备查看、交互式 Shell、自动验收和生产变更分别授权。只读查看使用固定查询，普通 SSH 会话按远端账号权限运行。连接前显示目标并复核权限。撤权、登出、停用设备或空闲超时后关闭会话。记录操作者、目标、起止时间及结果，默认不录入命令正文、口令或终端输出。

命令行与自动验收共用设备身份和权限检查。流水线使用明确配置的验收动作，不能复用管理员的交互会话。没有额外授权时，生产设备不开放交互终端或自动变更。

### 测试机上的自动验收

- [x] **B06　可选的 NAS Agent。** 提供 SSH 一键配置、重新启动、手动配对、心跳、能力上报、凭证轮换和解绑。SSH 与 Agent 共享设备标识。Agent 离线时显示可用能力，避免两个通道重复执行同一升级。
- [x] **B07　新增实机验收节点。** 流程选择测试机或测试组、候选 SPK、基准版本和超时。预检通过后才允许安装。同一设备上的冲突任务互斥。断线恢复先核对实际安装状态，取消和重试不重复执行已完成的升级。
- [ ] **B08　验证首装与升级。** 在测试机上分别执行全新安装、旧版升级、停止和重启。校验包摘要、实际运行版本、进程、HTTP、依赖、权限、DSM 主菜单注册、配置和数据库样例数据。菜单实际可见性等无法自动确认的部分单列待复核，不推断为通过。
- [ ] **B09　处理失败与备份。** 成功后按套件策略确认启动检查和升级副本清理，保留失败现场及脱敏日志，按恢复策略处理并通知负责人。演练启动失败、数据检查失败和中途断线。仅在有可用恢复方案时执行恢复，随后再验收。外部数据库单独验证备份恢复。
- [x] **B10　验收结果参与审批。** 记录设备、机型、DSM 构建号、原版本、目标版本、SHA-256、运行编号和各检查结果。审批只引用符合本次策略的证据。缺失、失败、过期或摘要不同须阻止自动放行或转人工。保留原有人工登记入口并区分证据来源。

```mermaid
flowchart TD
    A[检测上游版本] --> B[构建应用并生成 SPK]
    B --> C[静态兼容性校验]
    C --> D{测试设备升级预检}
    D -->|未通过或未知| E[停止并回传原因]
    D -->|通过| F[安装或升级套件]
    F --> G{启动、版本、菜单和数据检查}
    F -->|安装失败| H[保留升级备份和诊断日志]
    G -->|失败或未完成| H
    H --> I[按恢复策略处理并通知]
    G -->|通过| J[按策略清理并核对结果]
    J -->|异常| K[停止发布并通知]
    J -->|符合策略| L[回传验收证据并审批]
    L -->|批准| M[发布至指定渠道]
```

先用隔离测试包演练成功和失败，再验证真实应用。涉及数据检查的清理条件必须在删除快照前满足。

## 三、完善通用 SPK 构建能力

### 套件生命周期

- [x] **C00　移除平台组包环节的应用硬编码。** 前端和 Worker 不再按套件名或 ID 选择策略。用任意套件验证预检、快照、脚本副本识别、启动条件和策略复用。对应[配置说明](../platform/publishing.md#在-dsm-升级后自动清理备份)。存量项目上线与实机验证另记 C02。
- [x] **C01　统一生命周期配置。** 以可审批的修订管理安装、升级、启停、卸载、冲突 ID、端口、持久化路径、备份恢复和健康检查。编辑器可预览生成内容和权限要求。支持保留上游脚本，修改后只影响使用新修订的后续构建。
- [ ] **C02　迁移五个已有项目。** 将 Emby、MoviePilot、BookOrbit、qBittorrent、思源的专属行为迁到项目配方或配置，逐个回归。已审批旧修订继续可复现。再用第六个普通 Web 服务验证无需新增按套件 ID 判断的代码。
- [x] **C03　通用备份和清理。** 支持配置本套件相对路径、升级前备份、恢复步骤和进程或 HTTP 就绪检查。仅清理归属明确的本套件升级副本。失败、尚未启动、版本不符、检查未完成时保留，验证再次启动后的处理。清理随升级生命周期执行，无需 NAS 定时任务。
- [ ] **C04　多机型实机验收与回退。** 把通用机型校验带到临时验收源、实机记录、当前供源和回退预览。保留已有 DS920+ 接口的兼容性。用不同型号、架构和固件验证隔离，明确显示回退影响范围。

### 架构和依赖

- [x] **C05　按架构分配 Worker。** 注册实际执行平台和支持的目标架构。按任务选择 x86_64 或 ARM64 节点。镜像、导出程序和运行库均校验目标架构。无匹配节点时显示缺失能力，不能用错误架构代替。
- [x] **C06　一条流水线产出多架构 SPK。** 同一上游版本按目标并行生成独立制品，镜像、依赖和缓存按架构隔离。逐包验证后按发布规则整批晋级，按 NAS 机型、架构及 DSM 版本自动匹配安装包。某个必需架构失败时不允许部分放行，重试可复用已通过的制品。
- [x] **C07　套件依赖树。** 从 `INFO`、`conf/PKG_DEPS` 和组包配置生成直接和间接依赖，区分构建依赖与 DSM 运行依赖。能够定位循环、缺失、版本冲突、架构不符及不兼容的目标系统。
- [x] **C08　发布前检查依赖可用性。** 按目标设备已安装版本、渠道和可见套件源计算还需安装的依赖。对比正式源与第三方源的可用版本，展示缺项和建议顺序。必需依赖不满足时阻止发布，推荐依赖只提醒。

## 四、平台还可以补充的功能

P1 包括 D01–D05 和 D07，P2 包括 D06、D08 和 D09。设备与终端的访问控制在第二阶段同步交付，第四阶段 D06 扩展到按项目分配角色。

- [x] **D01　流水线模板市场。** 发布、搜索、预览和复用版本化模板。创建新项目时提示缺少的镜像、凭证和参数。升级模板时提供差异预览，已保存的项目保持原修订。
- [x] **D02　YAML 和 JSON 导入导出。** 支持流程、节点、连线和配方引用往返转换。支持从 Git 指定提交导入，导出后可比较版本并关联提交记录。导出只含凭证引用。跨实例导入时预览差异、重新绑定环境和凭证，校验通过后保存草稿，默认不触发发布。
- [x] **D03　比较两个 SPK。** 对比文件新增、删除、内容摘要、权限、配置、依赖、菜单、安装及升级脚本。能从版本详情和审批页面打开。同一输入的结果一致，大包比较限制解压体积。
- [x] **D04　内外网下载分流。** 同一目录可按授权网络或设备选择下载入口，图标和分段请求保持一致。校验实际可达性和文件摘要，外网目录不泄露内网地址，第三方直连包明确标注原站。
- [x] **D05　套件签名管理。** 管理员启用 SSPKS 独立签名后，平台为符合来源策略的新制品签发证明。保留 SPK 原始字节及上游签名。支持管理员核对来源与摘要后补签、轮换和撤销证书、在线核验及离线验签。审批、发布、验收和下载均检查签名。
- [x] **D06　项目级成员和权限。** 划分管理员、开发、审核和只读权限，分别检查项目、设备和命令行范围。页面、接口、审批链接和外部工具遵循同一授权。覆盖跨项目访问和撤权测试。
- [x] **D07　第三方源健康管理。** 持续检测目录可用性、响应时间、下载失效、校验异常、重复 ID 和备用目录使用情况。记录最近成功时间，异常和恢复分别通知，可对单个源复测。
- [x] **D08　存储和资源管理。** 按项目、节点与文件类型统计 SPK、镜像、依赖、日志、备份的占用。支持阈值告警和清理预览。保护使用中的制品和缓存，分别显示预计与实际释放空间。
- [x] **D09　AI 辅助修复构建。** 复用现有失败诊断与候选配方，生成可审阅的差异，在隔离环境重放失败步骤并展示测试结果。通过后由人工批准新修订。禁止读取终端会话、输出凭证或自行发布。

## 本轮本地回归

共通过 885 项自动化测试，未计入单独复测或浏览器联调次数。

| 范围 | 通过 | 本轮验证方式 |
| --- | ---: | --- |
| 服务端 | 495 | `mvn -f server/pom.xml test`，JDK 21，临时 SQLite 库、回环 HTTPS Git 与模拟设备 |
| 工作台 | 190 | 在 web 目录执行 `node --experimental-strip-types --test tests/*.test.mjs`，另通过格式检查、Vue 类型检查和生产构建 |
| Worker | 154 | `SSPKS_DATABASE_TESTS=postgresql,mysql python3 -B -m unittest discover -s worker`，包含临时 PostgreSQL 集群和断网 MySQL 容器 |
| 部署工具 | 44 | 打包 JAR 后设置 `SSPKS_BACKUP_TEST_SPRING` 指向配套 spring-test JAR，执行 `python3 -B -m unittest discover -s deploy` |
| DSM 菜单 | 2 | 按[菜单验证说明](../verification/menu-verification.md)配置 Chromium 和 Playwright 后执行 `node --test deploy/tests/test_verify_dsm_menu.mjs`，使用本地页面 |

另用新构建的服务端、临时 SSH 服务和 Chrome 验证了设备同步、命令行、订阅回退、独立签发及验签。macOS 升级包已在临时目录通过运行环境和文件摘要检查。本地测试未操作生产 NAS。随后已推送代码并将 `9422226` 部署到原 macOS 实例。

## 进行中与阻塞

- C02 已用[离线迁移工具](../verification/lifecycle-migration.md)对五份策略分别用原 ID 和替代 ID 生成新修订，在临时 JAR 和数据库上验证 10 组草稿均未继承审批且原修订不变。另有通用样例通过本地组包。线上五个项目已通过工作台审批并切换组包修订，保留原修订与三小时调度。迁移未触发构建或发布。五条流水线的完整回归及测试 NAS 升级仍待验证。
- B08、B09 已在隔离环境模拟安装、升级、重启、健康与样本检查、延迟清理及断线复核。SQLite、PostgreSQL 和 MySQL 已验证样本变化识别及隔离恢复，未覆盖运行数据。失败和待复核任务会[记录运行告警](../verification/acceptance-workflow.md#接收实机验收告警)，已覆盖重复轮询及超时。真实 DSM 套件进程、主菜单可见性、数据库样本、恢复与外部通知送达仍需在[专用测试机](../verification/nas-execution.md)验证。已在本机和隔离 Linux 容器验证[升级后首次启动失败时自动恢复](../verification/lifecycle.md#升级后首次启动失败时自动恢复)。该选项默认关闭，限已停机的单个独占目录。需要整包回装及多目录恢复时，另用[隔离测试机计划](../verification/test-plan.md)并单独授权。
- C04 已在隔离环境串起[按设备验收候选包](../platform/publishing.md#按设备验收候选包)、临时源和回退影响预览。[验收源测试](../../server/src/test/java/com/morningtider/spk/repository/DsmDeviceAcceptanceTest.java)、[回退预览测试](../../server/src/test/java/com/morningtider/spk/device/DeviceSupplyTest.java)和[实机记录测试](../../server/src/test/java/com/morningtider/spk/artifact/SpkRuntimeTargetTest.java)覆盖不同架构与固件、同型号设备独立供源、解绑后旧地址失效和版本不符拦截。Chrome 已验证从草稿预检到人工登记的页面流程。待在多台真实 NAS 上确认目录、安装与回退影响。
- C05、C06 的调度与整组发布已用两种架构的模拟 Worker 验证。已在本地 ARM64 主机完成两种架构的[离线组包验证](../operations/worker-architecture.md#本机验证组包架构)。双节点完整流水线和不同型号 NAS 的安装仍待验证。C08 检查有效目录和已知声明。测试安装计划仅接受可核实的已审批流水线制品，外部依赖不会自动安装。
- A07 的[恢复控制台](../operations/platform-backup.md)已在隔离副本验证切换和回切，没有执行生产切换。D04 的真实下载路径取决于部署网络，分流默认关闭。
- A04–A05 的渠道订阅按设备和套件 ID 独立分配。默认仅验证订阅令牌，启用[设备证书绑定](../platform/release-channels.md)后还校验受信网关提供的客户端证书身份。同一设备配置的其他源可能提供更高版本。D07 默认不主动请求第三方站点，需在公开源上启用计划。D08 支持 Worker 主动上报 Docker 用量，默认关闭，本轮只检查了本机引擎。
- 使用本地版本升级前检查[来源限制](../platform/source-policy.md)，未保存过策略时默认只允许流水线构建。旧版实例还需单独配置[设备主密钥](../verification/device-connection.md#部署前准备)。

## 完成记录

每完成一项填写一行，编号与上方勾选框对应。记录验证命令或报告位置，实机证据隐藏凭证和私有地址。

| 编号 | 变更与验证证据 | 部署和实机状态 |
| --- | --- | --- |
| 准备 | 已核对[包的入库和发布](../../server/src/main/java/com/morningtider/spk/artifact/service/impl/PackageStoreImpl.java)、[实机记录](../../server/src/main/java/com/morningtider/spk/artifact/controller/SpkRuntimeCheckController.java)、[验收源](../../server/src/main/java/com/morningtider/spk/repository/controller/DsmRepositoryController.java)和[升级脚本](../../worker/sspks/upgrade/sspks_upgrade.py)，写入四阶段清单 | 仅规划，不计入功能完成数 |
| B07 | [流水线实机验收](../verification/acceptance-workflow.md)。AcceptanceFlowTest、NasAcceptanceExecutorTest 和 test_nas_execution.py 覆盖逐台授权、设备锁、预检阻断、取消、断线与服务重启后的只读复核 | 临时数据库、模拟 SSH 和套件执行器通过。真实 NAS 另记 B08、B09 |
| B10 | [验收与放行](../verification/acceptance-workflow.md)。WorkflowAcceptanceTest、SpkSourcePolicyTest、AcceptanceFlowTest 和 acceptance.test.mjs 覆盖审批、发布、私有渠道、摘要与策略变化、证据过期、手工旁路和任务页面 | SQLite 完整流程通过，设备动作使用测试替身，人工登记与任务证据分开 |
| C00 | [升级脚本测试](../../worker/tests/test_upgrade.py)、[服务端策略校验](../../server/src/test/java/com/morningtider/spk/build/BuildUpgradePolicyTest.java)、[表单导入测试](../../web/tests/upgradePolicy.test.mjs)。后端 302 项、前端 108 项、Worker 100 项全部通过。五份策略逐一导入并分别以原 ID 和新 ID 用临时样例组包，检查写入的策略与脚本，10 组通过 | 本地完成，未部署，未更改 NAS |
| A01 | [安装包来源证据](../platform/source-policy.md)。SpkSourcePolicyTest 覆盖首次入库、相同文件重复提交、历史数据和手动或调度触发 | 本地 SQLite 和临时 SPK 通过 |
| A02 | [流水线来源限制](../platform/source-policy.md)。验证审批、回退、重复上传限制、修订并发保存、默认只允许流水线的管理接口 | 本地完成，未更改线上策略 |
| A03 | [设备预检](../verification/device-preflight.md)。PreflightChecksTest 和 TerminalFlowTest 验证同名 ID 隔离、端口、最低版本、路径、容量、不同架构以及未知状态 | 固定样本和临时制品通过。未在真实 DSM 安装 |
| B01 | [设备配置](../verification/device-connection.md)。DeviceApiTest 在临时 SQLite 检查保留、替换、清空密文及管理员访问。浏览器完成设备登记 | 本机数据库和模拟设备通过 |
| B02 | [指纹核对](../verification/device-connection.md)。JSch 与回环地址临时 SSH 服务确认首次探测和指纹错误时不发送密码，绑定后可认证 | 本机 SSH 通过，未接入生产群晖 |
| B03 | [设备同步与对照](../verification/device-preflight.md)。DeviceApiTest、DsmInventoryTest、deviceInventory.test.mjs 验证异常快照、离线保留、端口归属与版本对照 | 合成固件和本机 SSH 通过，真实 DSM 权限与状态输出待复核 |
| B04 | [命令行页面](../verification/device-preflight.md)。[页面回归](../../web/tests/deviceTerminal.test.mjs)覆盖设备绑定和权限。[双标签页回归](../../web/tests/browser/device-terminal.mjs)使用模拟接口验证原工作台继续操作、全屏、中断、刷新断开和重新授权。TerminalFlowTest 验证服务端会话 | 独立终端页使用模拟响应，未向 NAS 发送命令 |
| B05 | [会话授权](../verification/device-preflight.md)。TerminalFlowTest 验证生产确认、管理员密码、会话隔离、登出、撤权后重新连接、修改设备和审计脱敏 | 当前仅管理员能使用，独立单次交互授权。终端授权不用于自动安装 |
| C01 | [生命周期配置](../verification/lifecycle.md)。验证审批修订、旧配置兼容、原脚本保留和工作台窄栏预览。五份存量策略及一个通用样例分别按原 ID 与替代 ID 试组包，共 12 组 | 本地完成，未替换已发布包 |
| C03 | [备份与隔离恢复](../verification/lifecycle.md)。Worker 升级测试覆盖备份、失败保留、再启动检查、成功清理、归属与恢复校验 | 临时目录测试通过，未操作 NAS |
| C05 | [按架构分配 Worker](../operations/worker-architecture.md)。BuildArchitectureTest 与 test_worker_architecture.py 检查识别、领取、镜像和 ELF 校验 | 本机队列与样本通过。ARM64 主机上的 Docker 分别运行 aarch64 和 x86_64 容器并组包，错误架构均被拒绝 |
| C06 | [多架构发布](../platform/multi-architecture.md)。WorkflowAcceptanceTest、DsmPublishingFlowTest 和 spkMatrix.test.mjs 覆盖独立校验、失败重试、绕过拦截和整批冲突回滚 | 整批审批用模拟 Worker 完成。真实镜像分别离线组包，未在两台独立 Worker 上跑同一条流程 |
| C07 | [运行依赖检查](../verification/device-preflight.md)。测试 PKG_DEPS 条件覆盖 INFO、依赖路径、循环、版本和机型不兼容，构建归档单独列示 | 本地候选与模拟设备通过。第三方可用性和发布拦截见 C08 |
| A06 | [平台备份](../operations/platform-backup.md)。test_sspks_backup.py 使用临时 WAL、制品和加密配置验证在线备份、保留与失败通知。提供 systemd 定时器 | 本地 CLI 通过，未在主机启用定时器 |
| C08 | [发布依赖](../platform/dependency-availability.md)。DependencyAvailabilityTest、ReleaseChannelTest、BuildPackageInfoTest 和 dependencyAvailability.test.mjs 验证设备与公开源隔离、目录时效、推荐依赖和发布拦截 | 使用临时库、模拟目录和设备清单，未请求实际第三方源 |
| D01 | [模板库](../projects/workflow-library.md)。WorkflowTransferTest 与 workflowLibrary.test.mjs 覆盖版本竞争、差异预览、重绑与草稿隔离，浏览器验证新项目入口 | 本地数据库和模拟页面接口通过，未向线上发布模板 |
| D02 | [Git 与配置迁移](../projects/workflow-git.md)。WorkflowFileTest、GitWorkflowTest、GitPortableFlowTest 验证固定提交、格式转换、草稿关联和越权拦截 | 本地 HTTPS Git 仓库通过，不含调度与执行授权 |
| D03 | [安装包差异](../platform/artifact-diff.md)。后端验证摘要、权限、依赖、归档限制与篡改拒绝，浏览器检查筛选、分页和错误提示 | 本地完成，支持 gzip 和 XZ 应用归档 |
| B06 | [可选 NAS Agent](../verification/device-agent.md)。DeviceAgentApiTest、TerminalFlowTest、test_sspks_agent.py 及 Chrome 覆盖无 SSH 登记、一次性配对、换密、上报、预检、过期与撤销 | 回环模拟设备、临时库通过。默认只读，测试机主动领取见 F05。未向 NAS 安装客户端 |
| A07 | [恢复预览与演练](../operations/platform-backup.md)。test_sspks_backup.py 含离线 MVC 登录、机型筛选、真实下载响应、损坏凭证与校验失败测试 | 合成备份和隔离副本通过。未进行生产切换或通过 NAS 请求恢复实例 |
| D04 | [内外网分流](../platform/download-routing.md)。DsmDownloadRoutingTest、DsmRepositoryTest、test_download_routes.py 覆盖网段、转发头、图标、分段请求、重定向和摘要 | 回环 HTTP 通过。未启用线上分流，第三方原站和验收源保持原地址 |
| A04 | [发布渠道](../platform/release-channels.md)。ReleaseChannelTest 和 releaseChannels.test.mjs 验证审核状态、摘要晋级、来源限制、篡改拦截和稳定版隔离 | Chrome 与隔离目录验证订阅版和公开版并存，未向实际设备分发 |
| A05 | [按设备分批供源](../platform/release-channels.md#影响范围与撤销)。同机型独立订阅、组员变化、旧预览失效、暂停、恢复、回退、轮换、解绑和清理保护通过 | 临时数据库和本机 HTTP 验证，三种 Nginx 模板已检查，未部署或降级真实应用 |
| D05 | [独立签名和证书](../platform/artifact-signing.md)。SpkSigningTest、ReleaseChannelTest 和 signing.test.mjs 覆盖签发、换签、撤销、来源限制、内容被替换和旧链接拦截 | 临时数据库、Chrome 与真实本地 JAR 验证签发、导出和轮换，使用独立工具验签。[DSM 7 已移除原打包签名](https://help.synology.com/developer-guide/breaking_changes.html)，安装提示仍由 DSM 决定。未在线上启用 |
| D06 | [项目成员和测试设备权限](../projects/project-access.md)。ProjectAccessTest、TerminalFlowTest、PlatformMcpAccessTest 和 memberSpace.test.mjs 验证跨项目拦截、自审限制、撤权和设备权限 | 本地 Chrome、Spring 和临时数据库联调管理员授权、只读成员登录与账号切换。MCP 令牌需独立撤销 |
| D07 | [第三方源健康巡检](../platform/feed-health.md)。FeedHealthFlowTest 和 ExternalLinkProbeTest 验证轮换抽样、响应异常、失效恢复及重复项。浏览器验证默认关闭、间隔校验 | 使用模拟目录和下载响应，未请求实际第三方站点 |
| D08 | [资源与存储](../operations/storage.md)。StorageApiTest 和 storage.test.mjs 验证权限、阈值、占用归属和清理预览。浏览器验证用量和未配置目录提示 | 使用临时卷。本机 Docker 验证首次上报 READY 和重复请求 DEFERRED，未清理实际文件或开启线上采集 |
| D09 | [AI 修复试构建](../projects/recipe-replay.md)。DsmPublishingFlowTest 和 recipeReplay.test.mjs 验证同提交重放、阶段缺失、日志隔离、不同图标来源和审批条件 | 已验证绑定 HTTPS Git 凭据的原生任务试构建及撤权拦截。临时库和模拟 Worker 通过，未使用真实私库或模型。其余类型的隔离验证范围见 F07 |

### 本地补充验收证据

| 编号 | 实现与验证 | 范围 |
| --- | --- | --- |
| F01 | [隔离整包回退](../verification/test-plan.md)。test_sspks_test_plan 验证真实文件树复制、配置和数据双目录还原、模拟拒绝降级与现场保留 | DSM 安装命令使用替身，外部库走隔离恢复 |
| F02 | [数据库备份与恢复](../verification/database-lifecycle.md)。test_database 和 test_database_clients 检查 SQLite WAL、PostgreSQL、MySQL 备份、记录变更和隔离还原 | 临时数据库实例，不覆盖原库 |
| F03 | [数据库样本](../verification/database-lifecycle.md)和[菜单可见性](../verification/menu-verification.md)。test_nas_execution 验证清理前阻断，test_verify_dsm_menu 在 Chrome 校验可见、遮挡、重名及跨站拒绝 | 实际用户登录与真实包留 B08 |
| F04 | [测试机依赖计划](../verification/test-plan.md)。DependencyAvailabilityTest、dependencyAvailability.test.mjs 和 test_sspks_test_plan 验证审批、基线、顺序与失败逆序回退 | 仅由隔离机管理员核准的限时离线计划，生产机禁止执行 |
| F05 | [测试 Agent](../verification/device-agent.md)。DeviceAgentApiTest、NasAcceptanceExecutorTest、AcceptanceFlowTest、acceptance.test.mjs 和 test_sspks_agent.py 验证通道选择、授权、分段传输、重放拒绝及路径约束 | 测试夹具验证。真实 DSM 执行归 B08、B09 |
| F06 | [灰度保护](../platform/release-channels.md)。ReleaseChannelTest 验证证书、代理、暂停和回退，回环网关验证证书头与下载 | 回退范围为批次供源，设备安装恢复独立授权 |
| F07 | [隔离试构建](../projects/recipe-replay.md)。RestrictedRecipeReplayTest、test_build_worker 和 recipeReplay.test.mjs 验证隔离、重放与审批 | Compose 限 INFO 展示字段，BuildKit 另可调整产物路径，独立脚本保持命令和镜像，仅限无绑定、无凭证任务的工作目录 |
| F08 | [恢复控制台](../operations/platform-backup.md)。test_sspks_recovery 验证筛选、演练、停写检查、切换和失败回切 | 本机浏览器、临时 JAR 与隔离目录，服务控制使用测试程序 |
| F09 | [下载巡检](../platform/feed-health.md)。FeedHealthFlowTest、ExternalLinkProbeTest 和 feedHealth.test.mjs 验证限额与完整性检查 | 本地受控响应，未下载生产源文件 |
| F10 | [Git 同步](../projects/workflow-git.md)。GitWorkflowTest 和 workflowLibrary.test.mjs 验证读取、授权写入、基线变动和冲突处理 | 仅向临时 HTTPS Git 仓库写入，未推送到实际远程 |

# 升级设计方案

状态：提案，待评审。具体依赖版本在实施时选择仍受支持的稳定版本并锁定。

## 1. 技术与部署

后端 Java Spring Boot，前端 Vue 3 + TypeScript，数据库可配置 SQLite/MySQL/PostgreSQL，默认 SQLite。首期模块化单体，不引入 Redis、Kubernetes 或独立消息中间件；数据库持久化任务与定时计划，本地文件保存产物，存储接口保留对象存储扩展。

默认同一服务器部署 Nginx、API、数据库和 Worker。构建在 Docker 容器中执行；默认并发 1。初始可将后台 JVM 最大堆设为约 512 MB、构建容器内存上限约 2 GB/CPU 2 核，其余留给数据库、系统和文件缓存；这些只是待实测的初值，按任务配置。内存不足的项目拒绝调度或要求其他节点，不承诺全部源码可在 4 GB 机器构建。

```mermaid
flowchart TD
    UI[Vue 管理后台] --> API[Spring Boot API]
    WEB[公开下载站 / DSM] --> API
    API --> DB[(SQLite / MySQL / PostgreSQL)]
    API --> STORE[SPK / 日志 / 配方存储]
    API --> MODEL[可配置模型 API]
    DB --> WORKER[本机或远程 Worker]
    WORKER --> BUILD[一次性构建容器]
    BUILD --> STAGE[待验证产物]
    STAGE --> CHECK[静态检查 / 测试 NAS]
    CHECK --> REVIEW[人工或策略审核]
    REVIEW --> STORE
```

管理端、源接口和静态下载可由 Nginx 统一域名路由；正式管理入口必须使用 HTTPS。网站响应不能在 HTTP 测试阶段无条件强制升级资源协议。公开下载与后台会话分离。

## 2. 模块职责

| 模块 | 职责 |
| --- | --- |
| identity | 管理员、会话、密钥引用和审计 |
| catalog | 套件、版本、架构、DSM 范围、机型映射 |
| artifacts | 上传、解包、摘要、暂存、不可变发布文件 |
| projects | 仓库、上游版本规则、部署策略和目标矩阵 |
| recipes | 版本化构建配方及 AI 候选差异 |
| builds | 调度、租约、Worker 心跳、步骤和日志 |
| upstream | Release/Tag 检查、限流及定时计划 |
| ai | 服务适配、任务绑定、预算、工具边界 |
| validation | 静态检查、测试 NAS、验证报告 |
| publication | 发布快照、审批、索引缓存和撤回 |
| repository | DSM 协议、下载页面和下载授权 |

## 3. 数据模型

核心实体：Project、UpstreamSource、UpstreamVersion、Recipe、RecipeRevision、BuildTask、BuildAttempt、BuildStep、Worker、Artifact、ValidationRun、Package、PackageVersion、Release、Schedule、AiProvider、AiTaskBinding、AiInvocation、Secret、AuditEvent。

一个上游版本对应多个目标构建；每个构建引用不可变配方修订、源码提交与构建镜像摘要。Artifact 记录大小、SHA-256、来源、架构及存储位置；Release 引用已检查产物，不直接引用可变暂存路径。

构建状态：QUEUED → PREPARING → RUNNING → SUCCEEDED / FAILED / TIMED_OUT / CANCELLED。构建成功后产物仍为待验证。验证记录通过/失败/跳过及具体证据；发布单独为 DRAFT → PENDING_REVIEW → PUBLISHED → WITHDRAWN。

任务使用事务领取、租约和心跳。服务重启后检查运行容器和租约，不盲目重跑。项目、上游版本、配方摘要、目标矩阵及构建修订构成去重依据。发布通过事务创建不可变快照，再刷新索引；失败保留上一有效快照。

## 4. 配方与构建

配方使用带 schemaVersion 的 YAML/JSON，保存：来源与固定版本、目标、镜像引用、环境变量和密钥引用、依赖源、构建步骤、产物路径、SPK 元数据、安装升级服务模板、数据保留规则及验证命令。密钥只保存引用，不进入配方文本。

适配器覆盖：已有 SPK、预编译二进制、JAR、Python、Node.js、Go/Rust/C/C++，以及用户明确允许的容器应用。语言探测只生成候选；依赖 ABI、glibc、DSM 工具链和目标架构必须另行验证。早期逐类实现，未实现的策略报告不支持。

Worker 从有期限的任务凭证获取输入，将构建日志和产物上传回后台。容器不得挂载 Docker socket、宿主根目录或数据库配置；默认非特权、丢弃 capabilities、禁止提权，限制进程、资源与可写路径，任务结束销毁。容器不是完整的恶意代码安全边界；面向不可信多租户时应升级为独立虚拟机或专用构建主机，本期个人场景不开放匿名构建。

Docker 操作由 Worker 掌握，后台和 AI 无直接 Docker 控制权。依赖下载可联网，宿主内部管理接口和凭证服务需要网络访问限制。Git submodule、LFS 和自定义下载 URL 纳入同样的来源检查，防止通过仓库地址访问内网或云元数据端点。

镜像与源码固定摘要，缓存按可信来源与工具链分区。清理只处理过期且无运行任务/发布引用的数据。磁盘水位不足禁止新构建，保留现有发布文件。

## 5. AI 服务配置与执行

Provider 配置接口类型、名称、Base URL、模型、加密 API Key、超时、并发、重试和预算。优先实现 OpenAI 兼容接口，覆盖 DeepSeek、OpenRouter 和自定义兼容服务；支持协议适配器扩展。不能假设所有模型都支持工具调用、JSON 输出或相同上下文长度，需要测试并记录能力。

任务绑定单独指定仓库分析、配方生成、错误修复模型；备用链仅按管理员显式配置执行。配置改动在新调用生效，运行任务保留配置版本引用。模型地址只由管理员维护；认证头与错误响应脱敏。

AI 读取经过筛选的仓库文档、构建文件和日志。仓库内容视为不可信数据，其中的指令不能改变平台权限、泄露密钥或跳过审核。只开放受控工具：读取源码、提交候选配方、请求隔离构建、读取本任务日志。AI 不直接执行生产发布或访问生产 NAS。

分析结果包含证据、候选方案、缺失信息与已知限制，不以无依据的置信度决定发布。预算耗尽、连续相同错误、取消、无可用工具等条件立即停止修复循环，保留人工接管入口。

## 6. 上游、验证和发布

调度器采用项目时区，首期默认 Asia/Shanghai，数据库时间统一 UTC。跟踪 Release 与 Tag 分开处理；允许配置预发布、草稿排除、资产匹配和自定义版本比较。请求使用缓存/条件请求及限流退避；凭证按项目授权。

静态验证涵盖元数据、依赖、目标架构、动态库、服务文件、敏感内容和归档路径。运行验证使用专门测试 NAS，生产 NAS 不默认接受 AI 构建包。原生包验证安装/停止/启动/升级与数据保留；容器应用另检 Container Manager 依赖与持久卷。

发布自动化仅在项目启用、配方受信、必要目标完成、验证门槛通过且许可证处理已确认时执行。首次 AI 生成配方默认人工审核。撤回不自动卸载用户已安装软件；索引恢复旧版不等于数据库可降级。

## 7. 旧 PHP 站迁移

1. 保留原代码与 GPL 来源声明，导出现有配置、SPK、索引和校验和；真实密钥不进 Git。
2. 建立当前网页、SPK 元数据解析及 DSM 响应的对比样例，覆盖版本排序、架构、依赖和下载 URL。
3. 新服务先在独立端口运行，导入文件并重新解析，核对数量和摘要。
4. 用群晖测试安装、升级和断点下载；不得只用 HTTP 200 作为验收。
5. 验证后由 Nginx 切换，保留原站只读回退配置和数据备份。

优先迁移普通第三方 SPK。现有加密官方 SPK 解析不能默认为 Java 重写后立即支持，应独立实现并测试；未实现时在上传阶段明确拒绝，避免误报导入成功。

## 8. 评审决策

建议确认：Java + Vue、PostgreSQL、单管理员、默认同机构建、构建并发 1、人工审核发布、原生优先。开发分阶段推进，首期不追求所有语言自动适配。功能开发另建实施分支，本分支仅用于需求与设计评审。

## 9. 第三方源导入设计

新增 source-import 模块，实体包括 ExternalRepository、RepositoryQueryTarget、ExternalPackageSnapshot、ImportTask、ImportItem 和 SyncPolicy。使用源适配器统一输出候选元数据，复用任务调度、密钥服务、产物暂存、校验和发布模块。

标准 DSM 适配器按 unique、arch、major、minor、build、language 等参数查询目标矩阵，按包标识/版本/架构合并；字段与参数以接口实测为准。先保留原始响应的脱敏快照，再进行规范化，避免把目标过滤后的结果误当成全部仓库。

下载器限制重定向次数、目标地址、文件大小和时长，每次跳转重新检查网络目标；认证只发送到配置的允许主机，不能随任意重定向泄露。允许的内网源须管理员明确配置；禁止云元数据端点。支持 Range 时恢复下载，不支持时明确重新下载，避免拼接损坏。

同步使用源/包/版本/目标/内容摘要识别重复，认证或配额错误退避并显示待处理，不绕过限制。导入保存 provenance，平台下载 URL 指向本地不可变产物。未完成再分发确认的产物只留私有暂存，不能公开发布。

## 10. PHP 删除与收尾

目标是纯 Java + Vue 平台，不长期维护两套后端。阶段一迁移验收后给原实现创建可追溯 Git 标签，保存服务器配置与数据备份，切换至 Java 服务并验证；随后删除活动代码中的 PHP、Composer 依赖、Mustache 模板及 PHP-FPM 配置。删除前识别机型映射、静态资源、数据库导入代码和许可材料，分别迁入新模块，不整目录盲删。

验收包含：启动环境不安装 PHP、无 PHP 进程依赖、既有 DSM 安装更新与下载链接按迁移策略继续工作、备份可恢复。新项目实现未通过前不提前删除旧实现。

## 最新架构修订

JDK 21 + Maven，Linux 使用 Docker Compose 部署 Nginx、API、Worker 以及可选数据库服务。SQLite 使用持久目录，默认单 API 实例；三库分别维护迁移和验证任务领取事务语义，不依赖 PG 专属锁或 JSON 语法。切库需要导出、导入及完整性验证。

仅构建 DS920+ 单目标，保留目标配置扩展，不实现首期多架构调度。已有配方流水线：检测分支 SHA/Tag、固定提交、测试编译、打包、检查、审核发布。配方和源码都版本化；首次脚本及脚本变更审核，私有仓库凭证只读且临时注入。

项目测试由配方指定，未配置明确标记；实机验证单独记录。BookOrbit 不自动合并定制代码，不自动操作生产 NAS。SPK 版本号与应用版本、源码 SHA 分离，撤回软件不能替代数据库恢复。目录规划为 /opt/spk-platform/{data,artifacts,logs,workspace,backups}；备份包含加密主密钥恢复材料，真实凭证不进入 Git。

## 仓库观察器配置修订

SourceWatchConfig 保存 mode（RELEASE/TAG/BRANCH/AUTO）、有序 enabledSources、branch、匹配与预发布规则、versionPolicy、assetRules 和 initialBuildPolicy。默认 RELEASE；AUTO 必须显式启用，顺序默认 Release、Tag、分支。来源适配器返回 SUCCESS_WITH_CANDIDATES、SUCCESS_EMPTY 或 ERROR，只有 EMPTY 可进入下一已配置来源。保留来源事件、解析后的固定 commit 和候选预览。发布记录与构建去重跨来源关联，不因模式切换重复发布。

Spring Boot 使用 3 或 4 的受支持稳定版本，遵守 JDK 21 基线，选择前验证数据库驱动、迁移工具和测试框架兼容性，不在设计阶段臆定具体版本。

# 自动构建与工具链复核设计

[手册首页](../README.md) · [开发与验证](README.md) · [接入复核与验收建议](onboarding-review.md) · [网络与目录运维](../operations/network.md) · [Worker 手册](../operations/worker.md)

新增上游时，平台按固定提交中各工作目录的声明识别模板、版本要求和构建目标。例如同一个仓库内的前端与后端可有独立模板、镜像和依赖锁。项目名称和仓库地址只用于识别来源。相同工具声明在相同架构、预设和目录范围下使用同一套匹配规则。

## 实际使用

1. 在「构建与上游 → 上游资源 → Git 项目配置」填写可信公开 GitHub 仓库地址，保留「自动识别」和「自动匹配已同步的群晖」，点击「自动接入」。平台检查正式 Release、稳定标签、main 和 master，使用已同步清单判断架构。配方唯一、目标明确且符合策略时可立即构建、校验和发布。涉及成品 SPK、架构不明确、入口有歧义或发布保护时需确认或进入编排。详见[自动接入和失败恢复](../projects/configuration.md#自动接入和失败恢复)。
2. 需要单独验证某个要求时，到「构建配置 → 构建环境 → 工具目录」选择模板和架构。输入与项目声明相同的版本范围，点击「预览匹配」。核对来源、实际工具版本、镜像摘要和缓存核验时间。预览不会生成修订或启动构建。若受网络限制，按[版本目录的检测与切换](../operations/network.md#二核验并切换版本目录)定位。
3. 在「环境预设」维护可复用的执行器、目标平台、固定镜像、工具清单与资源额度。在「镜像缓存」「依赖归档」「资源与存储」分别检查实际文件和容量。预设中的工具版本应来自对应镜像。目录查询成功后，目标 Worker 仍需取得镜像和依赖。
4. 到「构建配置 → 构建环境 → 项目构建环境」选择项目和具体任务，按工作目录对照提交声明、步骤锁与 Worker 执行记录。点击「刷新」读取新结果。单独组包的任务复用已生成的应用归档，编译环境应查原应用的构建任务。
5. 在「工具目录」展开「流水线版本锁定记录」，可按项目、目录、来源、步骤、平台、工具或镜像筛选最近 50 条工具锁。每行对应某个修订中的步骤。点击项目名可筛选该项目的构建任务，再对照修订号选择对应任务。新增项目无需先在此登记。仅预览或单纯指定镜像不会生成记录。

### 示例与证据边界

某项目的前端清单声明 Node.js 22，步骤用 Docker 和 Buildx 调用 BuildKit。多个项目使用同一套脚本客户端时，锁里的 Bash、Python、Docker 和镜像摘要可以完全相同。按以下顺序核对前端使用的环境。

| 查看位置 | 能确认什么 | 缺少数据时怎么查 |
| --- | --- | --- |
| 提交中的构建声明 | 同一项目、仓库、凭证绑定及提交的分析结果，按工作目录列出识别到的技术栈、模板、版本范围和来源文件。每个要求属于对应目录。 | 报告缺失、被新提交替换或使用了替代源码归档时，直接核对任务实际输入。分析截断时核对未列出的目录。 |
| 执行步骤 → 配方锁定 | 当前任务引用的修订、执行镜像、工具锁及来源。BuildKit 步骤在这里锁定客户端。 | 旧修订或手工镜像可能没有工具锁。可按相同提交重新分析，保存新修订。 |
| 执行步骤 → Worker 执行记录 | 最近保存的一次尝试中，Worker 分阶段上报的容器镜像 ID、平台，以及日志预览内符合该步骤版本锁的工具核验行。镜像清单摘要和容器镜像 ID 可能不同。 | 未执行、日志已清理或预览被截断时可能缺测。按执行时间核对同一次尝试的完整日志。运行中的任务可在结束后刷新。 |
| 本次任务声明的基础镜像 | 工具准备阶段记录的固定 FROM 引用，非公开名称只列摘要。任务可能有多个 Dockerfile 或多个阶段。 | 动态引用、未固定摘要或未记录 FROM 时无法推断具体镜像。检查对应的构建阶段和编译器输出。 |

[环境查询服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/ProjectEnvironmentServiceImpl.java)通过 `GET /api/admin/toolchains/tasks/{taskId}` 提供只读查询，仅复用已保存的分析、配方和同一次尝试的日志预览。查询不会访问仓库或镜像站，也不会重新构建。脚本可以打印文本，日志核验行仅作排障参考。发布与调度仍分别执行各自的依赖和准入检查。

## 从提交到执行

| 阶段 | 输入和输出 | 失败时如何处理 |
| --- | --- | --- |
| 定位 | 将上游引用固定到提交 SHA，按工作目录读取项目清单、版本文件、锁文件和 Wrapper 声明，生成模板、工具约束与证据 | 文件缺失、扫描截断或入口有歧义时核对源码及工作目录。避免把默认分支的最新文件混入指定提交 |
| 匹配 | 新项目优先选择唯一兼容的环境预设。无匹配时按当前授权查询公共目录或同范围缓存，返回实际版本与目标摘要 | 多个预设同时符合要求时消除重叠。约束无交集时先定位相互冲突的声明 |
| 保存 | 保存镜像、执行器、步骤输入、资源上限和锁定值，按流程审批修订。版本标签供查看，执行引用保留不可变摘要 | 拒绝伪造预设、非法工具组合、格式不全的锁和不符合策略的镜像 |
| 执行 | 目标架构的 Worker 领取租约，准备固定源码和镜像。公共工具链步骤还要校验工具与依赖，在隔离容器内使用本次输入 | 校验不通过时停止。可先检查「准备并核验工具链」日志，再区分目录查询、镜像拉取、依赖准备、编译及组包失败 |
| 发布 | 依据产物、目标 DSM 和实际可见来源解析直接与传递运行依赖 | 运行套件不足时阻止发布。一个设备的已安装清单只适用于该设备 |

新项目匹配的流程图见[网络与目录运维](../operations/network.md)。下图展示一条已有自动修订在**新提交**上的复核。未触发新运行时，常规上游检查不会因此创建构建任务。

```mermaid
sequenceDiagram
    participant S as 流程调度
    participant A as 源码分析
    participant T as 工具目录
    participant R as 配方与运行快照
    participant W as Worker
    S->>R: 读取已审批修订和步骤来源
    S->>A: 按项目与固定提交扫描一次
    A-->>S: 工作目录、模板、工具要求
    S->>T: 按原来源和目标平台复核旧锁
    alt 原锁满足约束
        T-->>S: 沿用原步骤和摘要
    else 同来源范围有兼容替代
        T-->>S: 新镜像与版本锁
        S->>R: 创建并审批派生修订，记录父修订
        S->>R: 本次构建与组包共同引用新修订
    else 无法验证或有歧义
        T-->>S: 返回具体错误
        S-->>S: 终止本次适配
    end
    opt 复核通过并进入队列
        W->>S: 预检，申请匹配的任务
        S-->>W: 租约、不可变输入和所需出口标识
        W->>W: 准备镜像、依赖并执行步骤
        W-->>S: 日志、核验结果、产物或失败原因
    end
```

### 查询与锁的边界

[源码分析](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/UpstreamAnalysisServiceImpl.java)给出每个工作目录的候选模板及 [工具要求](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolRequirement.java)。预览与初次接入共用 [ToolchainCatalog.resolve](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCatalog.java)。它接收 `template`、`platform` 和 `tools`。每条工具要求包含工具名、约束和证据，单次最多 64 条，约束最长 180 个字符。支持的 Linux 目标为 `linux/amd64` 和 `linux/arm64`。由模板补足未显式指定的主工具，再检查重复和冲突约束。管理接口和请求体见[开发与集成入口](../operations/network.md#开发与集成入口)。

保存时，`autoToolchain` 记录工具来源，`toolchainLock` 记录平台、确切工具版本和按需核验的辅助工具摘要。示意值 `linux/amd64;go=1.23.4` 表示在 amd64 的 Linux 上锁定一个 Go 版本。镜像摘要保存在独立的 `image` 字段。实际版本来自解析或探测结果。

| 记录来源 | 保存内容 | 新提交中的处理 |
| --- | --- | --- |
| 自动匹配预设 | `preset:<模板>`。要求预设注明平台和工具，无固定依赖归档。保存时重新检查镜像、执行器、版本与资源限制 | 先匹配原锁。超出范围时只在同架构、同执行器、工具相符且不含固定归档的预设中重新选择。没有候选返回 `0040110`，多个候选返回 `0040089` |
| 工具目录匹配 | `autoToolchain` 是模板名，目标架构子清单摘要固定 | 先核对来源授权和旧锁。超出范围时重新查询当前授权目录与同范围缓存。撤销授权后不使用历史结果绕过限制 |
| 已审批镜像探测 | `script` 或 `buildkit`，记录本地客户端镜像的工具 | 脚本保持原样，Worker 按锁检查实际版本。项目自己的编译镜像需另查日志 |
| 手工指定和早期修订 | 没有自动来源标记。包含绑定固定依赖归档的预设及旧手工镜像 | 沿用已保存输入。需要持续复核时重新分析、选择自动匹配并保存新修订，保留旧修订用于回退 |

[复核实现](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowAdaptation.java)收集 `BUILD_APPLICATION` 和 `BUILD_SPK` 引用的主配方、多架构分支、备用配方及内联循环。外部项目调用保留独立快照。只有已审批、指定了组包输出步骤并使用公共工具链协议或预设标记的修订才进入自动复核。提交不符、分析截断或「工作目录 + 模板」不能唯一定位时停止。

步骤变化后，[保存入口](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildPipelineServiceImpl.java)重新计算所需 Worker 协议。替换预设时，超时、CPU、内存、进程数、临时空间和文件大小上限分别取旧审批值与新限制中更严格的值。派生修订以 `auto:<原修订 ID>` 记录审批来源。运行快照同时更新构建与 `PACKAGE_SPK` 组包的引用。原编排、原审批记录、历史运行和已领取任务保持原状。

[配方映射](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml)的 `findStages` 保留预设标记供平台复核，`findTaskStages` 在派发时过滤 `preset:` 工具锁。Worker 按已锁定的镜像和资源边界执行该预设，不能据此获得额外公共下载权限。公共工具链使用协议 17，脚本和 BuildKit 客户端工具锁分别使用 19、20。节点支持范围见[领取能力](../operations/worker.md#领取能力)。

### 混合仓库的版本继承和复核

平台从固定提交的 Git 树统计子模块引用（`160000 commit`）。扫描上限为 2 MiB，只统计完整记录，报告仅提示已发现的数量。子模块不参与普通文件匹配，平台不会自动拉取。仅保留 `.gitmodules` 的仓库不会触发这条提示。

若构建需要子模块，请核对主仓库记录的子模块提交，补充相应的依赖归档，并确认构建时能从预期目录读取源码。同一步骤不能同时使用自动工具链和固定归档，具体限制见[自动依赖准备](../operations/automatic-dependencies.md)。

当 `package.json` 缺少有效的 `build` 脚本时，分析结果只提示 `compile`、`build:prod` 等常见的候选名称，不执行脚本，也不会自动填入配方。请先核对脚本内容和产物路径。使用 npm、pnpm 模板时，在「package.json 构建脚本」中手动填写脚本名，例如 `compile`，再按流程审批。

每个构建步骤沿用已审批的工作目录和模板。上游增加一个同名或同语言的模块时，平台不会将旧步骤自动迁到新目录。父目录的 `.tool-versions` 按工具分别继承。例如根目录指定 Node.js 22 和 Go 1.23，`services/.tool-versions` 只指定 Python 3.12，`services/api/go.mod` 仍要同时满足 Go 1.23 和模块声明。子目录可以单独改用其他 Go 版本。同一文件重复指定同一种工具时需要确认。

对于 npm 和 Yarn Classic，平台从工作区根目录的 `package.json` 读取 `workspaces` 数组或 `workspaces.packages`。成员可以写成 `apps/web`、`packages/*` 等路径，单个星号只匹配一层非隐藏目录。平台只检查固定提交中已读取的成员清单，将 `engines` 和 `packageManager` 要求合并到根步骤。成员的本地 Volta 设置和工作区外的示例不会改变根步骤。版本要求没有交集时停止匹配。递归通配、排除表达式等无法静态确认的规则需要维护者核对。工作区版本匹配成功后，仍需核实[离线依赖](../operations/automatic-dependencies.md)、构建顺序与最终启动入口。

例如根目录允许 Node.js 20 及以上，子模块升级后要求 22 及以上。若旧步骤使用批准的 Node.js 20 预设，平台仅在同类预设里寻找兼容替代。匹配唯一时，构建和组包会共同引用这次派生的新修订，原审批记录和已运行任务保持原状。

| 新提交复核提示 | 处理方式 |
| --- | --- |
| `0030103` 原工作目录无法唯一定位 | 重新分析提交，检查目录迁移、上游输入和产物路径 |
| `0030104` 原工作目录已无法匹配模板 | 核对清单和锁文件，确认模板、构建命令和应用入口 |
| `0030105` 包管理器切换或有多个候选 | 同目录存在多种锁文件时，优先核对 `packageManager`。若从 npm 切换到 pnpm 等其他工具，还需核对安装命令、离线依赖和新修订的审批 |

### 镜像站登记与启用时序

管理员从「工具目录 → 配置版本目录 → 新增镜像站」保存候选。只有保存接口接收镜像地址和可选 CDN 域名。检测与启用都提交已登记的站点标识、修订、模板和目标架构，服务端再读取地址。完整请求体见[接口说明](../operations/network.md#开发与集成入口)。

```mermaid
sequenceDiagram
    participant A as 管理员
    participant P as 平台
    participant D as SQLite
    participant O as OCI 镜像站
    A->>P: 保存候选站点
    P->>D: 检查标识和修订，写入候选
    A->>P: 刷新列表
    P-->>A: 返回当前选择及候选修订
    A->>P: 检测能力
    P->>D: 按标识读取并核对修订
    P->>O: 按模板检查标签、架构、摘要和下载
    P-->>A: 返回各阶段结果，保留当前选择
    A->>P: 核验并启用
    P->>D: 重新读取并核对修订
    P->>O: 重新执行能力检查
    alt 核验通过且出口未变
        P->>D: 仅在站点修订仍相符时更新当前选择
        D-->>P: 返回实际写入行数
        P-->>A: 切换成功或报告修订冲突
    else 检查失败或出口变化
        P-->>A: 说明原因，保留当前选择
    end
```

[站点维护服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/ToolchainMirrorServiceImpl.java)在保存时检查地址格式，不联网。新增以修订 `0` 提交，每次保存后生成新的正整数修订。编辑、删除只允许操作尚未启用且修订一致的站点。标识删除后重新登记也要使用新的修订，旧页面不能沿用原检测结果。部署站点的地址由启动配置提供，检测和切换使用修订 `0`。

[目录核验](../../server/src/main/java/com/morningtider/spk/build/toolchain/MirrorCatalog.java)在写入选源记录前完成网络请求。平台新增的站点只允许直连。[连接检查](../../server/src/main/java/com/morningtider/spk/build/component/PublicMirrorSockets.java)覆盖版本请求、本站匿名令牌请求和下载跳转，检查 DNS 返回的所有地址及实际套接字对端。文件请求只可跳转一次到该站点登记的精确 CDN 域名，不转发认证头。工具目录的网络出口测试遵守相同规则。

[缓存范围](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolchainCache.java)包含目录主机、出口和实际代理。平台站点还包含站点修订，修改 CDN 后也要重新核验。启用站点只影响后续需要目录查询的操作。既有构建锁和镜像摘要仍受原修订约束，镜像拉取须由 Worker 独立授权。

## 支持的工具与限制

| 工作目录所需的工具 | 自动目录和执行方式 |
| --- | --- |
| Node.js、npm、pnpm、Yarn Classic | Node 官方镜像。使用镜像内置 npm 或核对 npm 发行元数据后锁定管理器版本和 SHA-512。带原生程序的 pnpm 按 Linux CPU 选择。 |
| Python、pip | Python 官方镜像。识别 pyproject、版本文件和锁文件。项目要求特定 pip、Poetry 或 uv 运行版本时，需有包含该工具的合适环境。 |
| JDK、Maven、Gradle | 从 Maven 或 Gradle 官方镜像同时匹配构建器版本和 JDK 主版本。只取 Wrapper 声明的版本，不执行项目里的 Wrapper 下载逻辑。 |
| Go、Rust、Cargo | Go 和 Rust 官方镜像。按工具链文件与模块约束解析，容器禁用额外的自动下载。 |
| .NET | 从 Microsoft 容器注册表的 `dotnet/sdk` 选择稳定 SDK，锁定目标 Linux 架构的子清单。优先读取 `global.json` 和 `.tool-versions`，缺少 SDK 指定时可按单一 `TargetFramework`（例如 `net8.0`）匹配同系列 SDK。多目标、额外 workload 或运行时需要核实。 |
| PHP、Composer | 匹配 Docker Hub 官方 PHP CLI 镜像，使用 Packagist 的版本和 PHP 约束选择 Composer，再从 Composer 官网锁定 PHAR 的 SHA-256。需要额外 PHP 扩展时使用含相应扩展的预设。 |
| C/C++、CMake | 按 GCC 约束选择官方编译镜像，从 PyPI 匹配目标架构的 CMake manylinux 发行包并锁定 SHA-256。Worker 只展开原生程序与资源。显式要求 Clang、特定系统库或交叉编译工具时需提供相符的预设。 |

版本范围按稳定版数字段解析，支持比较符、区间、通配符和常用组合。目录在有限页内寻找可用的稳定版，不保证找到所有历史版本或跨页全局最高版本。版本无交集、锁文件不完整、没有目标架构、镜像或校验不符、超出预算均会停止。项目锁定的是构建步骤与镜像。产物是否包含运行时、许可证是否允许再分发、NAS 上能否安装是另外的检查。

## 已审批的自定义脚本

迁移保留原脚本、工作目录、依赖归档、镜像摘要和资源上限。平台区分三类版本。

| 核验位置 | 依据 | 发生冲突时 |
| --- | --- | --- |
| 脚本执行环境 | 使用本地已审批镜像，探测 Bash、命令中使用的 Git 与 Python，以及 BuildKit 步骤的 Docker 和 Buildx。 | 每次运行在执行脚本前复核。镜像缺失、架构错误或工具不匹配时停止。 |
| 构建容器 | 读取固定提交中的 Dockerfile、脚本同目录的 Dockerfile 和内嵌的 FROM，识别字面量 ARG、镜像摘要和多阶段别名。 | 单一明确的 Node.js 或 Python 镜像版本与工作目录清单的简单数字范围无交集时停止。复杂范围、多版本、动态引用交给已审批构建脚本处理。 |
| DSM 运行环境 | 根据 SPK 的 INFO、目标机型及实际可见目录核验套件及传递依赖。 | 找不到匹配项时阻止发布。构建容器的 Node.js 或 Python 版本不能证明设备上的运行依赖可用。 |

在「项目构建环境」可查看客户端版本和基础镜像声明，完整上下文见「准备并核验工具链」日志。镜像标签是声明值，实际编译器版本以容器的构建日志为准。复用上游发行包的步骤会核验文件和归档，无需额外选择编译器。自定义脚本自行管理下载和安装过程，平台不会自动改写既有脚本的安装命令或替换上游固定的镜像。

### 迁移与回退

1. 管理员读取当前编排和已审批的应用构建修订。在对应平台的 Worker 安装目录将选中的脚本步骤 JSON 数组通过标准输入交给 `python3 -m sspks.build.sspks_script_tools`。输入仅取自已审批的本地镜像步骤。探测容器断网、只读，无项目挂载，仅执行固定版本命令。输出按步骤给出镜像、模式和版本锁，不包含脚本内容。
2. 核对步骤键和镜像，复制应用构建配方，只补充 `autoToolchain` 和 `toolchainLock` 后保存为新修订。隔离试跑使用同一个提交、同一组输入和当前组包策略。确认 SPK 校验通过后审批并切换。普通脚本支持具名依赖归档。BuildKit 需要精确的 Git 提交，不能绑定替代源码的归档。
3. 管理员通过 `POST /api/admin/upstream/projects/{projectId}/workflow/toolchain-migration` 提交 `expectedRevision`（当前流程修订）、`fromRevision`（原应用配方）和 `toRevision`（新配方）。只支持直接引用的应用构建节点。配置已变更、审批缺失、脚本或镜像改变、节点含备用配方或多架构分支都会拒绝切换。
4. 切换生成新流程修订并延续旧的按变更调度去重记录，原调度、审批、发布节点不变。手动运行和新的上游输入仍按原配置执行。需要回退时，用最新流程修订交换上一步的两个配方 ID 再提交。切换和回退本身都不会触发构建或发布。

## 执行、配置与排障

- 先在平台和对应 Worker 核对 `SPK_TOOLCHAIN_PUBLIC_ENABLED` 与原始镜像仓库授权。目录来源、拉取站点、代理及下载域名各有作用范围。完整配置和失败码见[网络与目录排障](../operations/network.md#五诊断与恢复)。
- 在目标 Worker 的日志核对镜像摘要、平台、配置 ID、工具实际版本和输入。普通构建容器断网。识别到临时传输错误时可在任务预算内有限重试。证书、摘要、架构、权限和策略错误需要先修正输入或部署配置。受限 AI 回放禁止发起自动下载。
- 依赖格式、可信来源与离线限制见[自动依赖准备](../operations/automatic-dependencies.md)。DSM 安装依赖见[发布前套件依赖分析](../platform/dependency-availability.md)。平台不会在生产 NAS 自动安装缺失的运行套件。

## 同一个失败为何一直显示

执行记录保存各次运行当时的结果。更新平台或再次检查上游不会修改既有记录。相同输入在组包校验或发布节点失败后，定时检测不会自动重放这些节点。核对调度记录中的跳过原因、执行编号和实际完成时间，可以区分旧失败与新失败。

- 对于“组包失败 · 静态校验 SPK”，先看校验日志里的目标架构、归档、INFO 和脚本问题。已经生成应用归档的独立组包节点可以复用该归档。修复源文件时应使用更新后的输入。
- 对于“发布失败 · 依赖未满足”，查看发布目标对应的 DSM 运行依赖树和可用来源。构建容器中的工具无法替代 NAS 的运行套件。
- 在「流程跟踪」重试失败节点会继续后续流程，可能直接发布。有自动审批或发布的流水线，做单步诊断时应在隔离工作区验证。

## 扩展和回归验证

接入已支持生态的新项目时，先对固定提交分析工作目录，核对目标架构、预设和依赖声明。只有新增生态或协议才需要扩展平台。按下列边界检查变更。

1. 源码分析只解析静态声明，保留证据。补全工具与模板映射、[版本匹配](../../server/src/main/java/com/morningtider/spk/build/toolchain/ToolVersions.java)和冲突样例。不得根据项目名选择镜像、命令或依赖版本。
2. 新增[可信镜像解析](../../server/src/main/java/com/morningtider/spk/build/toolchain/TrustedToolImages.java)时核对来源许可、架构、不可变摘要和缓存范围。失败时停止，不执行上游提供的自动安装命令。
3. [Worker 工具校验](../../worker/sspks/build/sspks_toolchain.py)与平台锁格式应一致。验证普通容器断网、固定输入可重放、客户端镜像与内部编译镜像没有混淆。
4. 分别测试新接入、旧锁兼容、旧锁冲突、预设重复或缺失、权限撤销、双架构、备用分支与循环。确认旧修订和手动固定镜像不变，构建与组包使用同一派生修订。界面应展示来源、核验时间与错误原因。

在仓库根目录运行下列定向检查。服务端使用 JDK 21，Worker 使用具备 Pillow、packaging 和归档过滤能力的 Python 环境。工作台需已安装锁定依赖。

```sh
mvn -f server/pom.xml -Dtest=ToolDeclarationsTest,BuildLocationTest,AnalysisTemplatesTest,ToolchainCatalogTest,ToolchainCacheTest,ToolchainDirectoryTest,RegistryIndexTest,PublicMirrorSocketsTest,AutomaticToolchainFlowTest,WorkflowToolchainMigrationTest,ScriptToolchainFlowTest,NetworkRoutesTest test
(cd worker && python3 -B -m unittest tests.test_network_routes tests.test_toolchain tests.test_script_tools)
(cd web && npm run typecheck && npm test)
python3 -B tools/docs/check-links.py
```

这些检查不能证明指定出口能访问真实站点。上线前应另外验证目标平台的在线预览、强制检测、空缓存拉取、重复构建和断网复用。使用隔离项目，分别记录目录响应、实际下载、构建产物与发布检查结果。历史样本和覆盖边界见[离线回归记录](../archive/automatic-regression.md)和[原始失败输入复测](../archive/automatic-regression.md#原始失败输入复测)。

# 自动构建与工具链复核设计

[手册首页](../README.md) · [开发与验证](README.md) · [接入复核与验收建议](onboarding-review.md) · [网络与目录运维](../operations/network.md) · [Worker 手册](../operations/worker.md)

新增上游时，平台按固定提交中各工作目录的声明识别模板、版本要求和构建目标。例如同一个仓库内的前端与后端可有独立模板、镜像和依赖锁。项目名称和仓库地址只用于识别来源。相同工具声明在相同架构、预设和目录范围下使用同一套匹配规则。

## 实际使用

1. 在「构建与上游 → 上游资源 → Git 项目配置」填写已授权的可信公开 Git 仓库地址，保留「自动识别」和「自动匹配已同步的群晖」，点击「自动接入」。平台检查正式 Release、稳定标签和远端默认分支，使用已同步清单判断架构。配方唯一、目标明确且符合策略时可立即构建、校验和发布。涉及成品 SPK、架构不明确、入口有歧义或发布保护时需确认或进入编排。详见[自动接入和失败恢复](../projects/configuration.md#自动接入和失败恢复)。
2. 需要单独验证某个要求时，到「构建配置 → 构建环境 → 工具目录」选择模板和架构。输入与项目声明相同的版本范围，点击「预览匹配」。核对来源、实际工具版本、镜像摘要和缓存核验时间。预览不会生成修订或启动构建。若受网络限制，按[版本目录的检测与切换](../operations/network.md#二核验并切换版本目录)定位。
3. 在「环境预设」维护可复用的执行器、目标平台、固定镜像、工具清单与资源额度。在「镜像缓存」「依赖归档」「资源与存储」分别检查实际文件和容量。预设中的工具版本应来自对应镜像。目录查询成功后，目标 Worker 仍需取得镜像和依赖。
4. 到「构建配置 → 构建环境 → 项目构建环境」选择项目和具体任务，按工作目录对照提交声明、步骤锁与 Worker 执行记录。点击「刷新」读取新结果。单独组包的任务复用已生成的应用归档，编译环境应查原应用的构建任务。
5. 在「工具目录」展开「流水线版本锁定记录」，按执行镜像查看最近 50 条锁。按引用状态筛选后，还可以搜索项目、目录、步骤、平台、工具或摘要。每行对应一个修订中的步骤。项目仍存在时可以点击「查看任务」，再按修订号选择任务。仅预览或手动指定镜像不会生成锁。
6. 在「Docker 资源」核对[主机采样、项目容器和镜像保护原因](../operations/worker.md#查看与回收-docker-资源)。需要为项目指定可替换的脚本执行镜像时，先阅读[镜像恢复与项目环境适配](../operations/worker.md#镜像恢复与项目环境适配)。

### Python 资源的目标平台与 ABI

新增 Python uv 资源或环境依赖时，编辑器只查看本流程选中的修订、架构和版本锁。举例而言，`linux/arm64;python=3.12.16` 对应 `linux-aarch64` 与 `cp312`。多架构、未知机型或解释器版本不唯一时，有歧义的输入留空，需明确选择或绑定上游端口。后续切换修订不会改写已保存或手填的资源参数。执行前需确认 wheel 对目标平台和 ABI 可用。

## 管理识别规则和新增编译工具

进入「构建环境 → 语言与工具规则」。内置模板负责识别项目，环境预设提供实际使用的镜像和工具版本。表格展示当前用于识别的标记及模板支持的工具范围。点「调整规则」打开弹框。工具清单来自平台和 Worker 共用的目录，只读。Maven 预设需登记 `maven` 和 `jdk`。CMake 预设需登记 `gcc` 和 `cmake`，项目声明需要 `clang` 时还要提供匹配的版本。「gcc 版本要求」只限制主工具。要给已锁定的脚本增加命令检查，可在项目内配置[附加版本要求](../operations/worker.md#镜像恢复与项目环境适配)。

可以在弹框里停用模板，修改标记、主工具版本要求或指定唯一的环境预设。点击「标记文件」右上角的 ＋ 添加一组，点击输入框右侧的 − 移除该组。最多 8 组，每组最多 4 个文件名，用空格分隔。同组文件需要同时存在于同一目录，匹配任意一组即可。例如 npm 的两个输入框分别显示 `package.json package-lock.json` 和 `package.json npm-shrinkwrap.json`。

内置模板会显示默认标记。只改版本要求会继续沿用默认标记。删掉部分组后只用保留的组，全部清空后恢复默认。新增编译工具至少填写一组。支持精确文件名和星号加扩展名。不要填写仓库地址、项目名、目录路径或命令。多个模板命中时需核对目录和构建步骤。

「保存规则」立即提交当前修订。取消或按 Esc 放弃本次编辑。再次点「调整规则」可继续编辑，或确认恢复默认、移除扩展。保存失败会保留表单。若提示修订过期，先复制要保留的内容，关闭后重新加载，核对新版本再修改。

预览、自动接入和后续复核遵循同一规则。npm 模板必须锁定 Node.js，python 和 pip 模板必须锁定 Python。若项目对随运行时提供的 npm 或 pip 没有版本限制，预设可以省略该包管理器的版本，平台也不会虚构版本锁。指定版本号或范围后，预设必须登记满足要求的包管理器版本。运行镜像仍需包含构建命令实际使用的工具。

### 什么时候需要新增工具

内置模板已经识别的项目通常无需另建工具。新增工具会创建独立的识别规则，不会向镜像安装程序，也不会把工具追加到内置模板。以 Crystal 为例。

1. 在「环境预设」登记能离线编译的 shell 镜像，指定架构、镜像摘要和工具版本，例如 `crystal=1.7.3`。在 Worker 预先准备同一镜像。该模式不绑定固定依赖归档。
2. 点「新增编译工具」，在同一弹框填 `crystal`，探测参数选 `--version`，标记填 `shard.yml shard.lock`，版本要求填 `>=1 <2`，选择刚登记的预设并点「保存规则」。使用 `zig` 时可以选 `version`，标记填 `build.zig`。选项只支持 `--version`、`-version`、`version`，探测输出支持点分数字版本和单段主版本。单段版本需独占一行且无其他输出，例如 `21`、`compiler 21` 或 `compiler version v21`（工具名须匹配）。若要求 `21.2`，仅报告 `21` 不能通过。点分版本取首行的正式版本号，可附带括号或方括号内的构建说明。预发布后缀不当作正式版。登记三段及以上时必须逐段完全一致。登记两段时要求覆盖整个小版本，例如 `21.0` 不能用于 `>=21.0 <21.0.1`。预设只登记 `21` 时，Worker 允许同一主版本下的所有小版本。因此平台和项目的要求都必须覆盖整个 `21.x`。例如 `>=21 <22` 可以匹配，`>=21 <21.1` 需要在预设中登记实际可核验的完整版本。
3. 点击「去工具目录预览」，核对预选的模板和目标架构，再点击「预览匹配」。版本冲突、缺少预设、镜像未固定、架构不符都会阻止匹配。指定预设时不自动改用公共下载。
4. 重新分析固定提交。扩展工具会读取最近的 `.tool-versions`，与管理员约束共同参与匹配。在「自动接入」核对并编辑构建命令、离线依赖、产物目录及启动命令，确认后再启用。界面给出的 `工具名 build` 和 `dist` 只是初始建议。工具需要联网安装依赖或有多个构建阶段时，需另行配置对应依赖或编排。
5. 查看「项目构建环境」中的版本锁和实际探测结果。探测发生在离线构建容器内，执行项目脚本前。缺少编译器或实测版本不符时步骤失败，不会改在平台主机执行。

`GET /api/admin/toolchains/languages` 返回生效修订和候选配置。弹框只编辑副本。`PUT` 携带读取时的 `revision` 和完整 `rules`，原位替换一项，新增项追加，恢复默认和移除扩展在确认后直接提交。配置最多 48 项，每项最多 8 组标记，每组最多 4 个文件。并发保存返回 `0040132`。规则影响下次分析、匹配和新修订。旧修订继续持有既有版本锁。

```mermaid
sequenceDiagram
    participant A as 管理员
    participant S as 上游分析
    participant C as 工具目录
    participant W as Worker
    A->>C: 保存标记、版本范围、探测方式和预设
    S->>C: 固定提交下的目录和版本声明
    C->>C: 合并约束并核对预设、摘要与目标架构
    C-->>A: 返回候选或明确失败
    A->>S: 核对命令并保存修订
    S->>W: 下发步骤、镜像和扩展工具版本锁
    W->>W: 核对镜像并在隔离容器内探测
    alt 版本不符
        W-->>S: 步骤失败
    else 探测通过
        W->>W: 执行已审批步骤
    end
```

[共享目录](../../worker/sspks/config/toolchains.json)由前端、Java 和 Worker 同时读取，发行前逐字节核对 JAR 资源。[平台规则](../../server/src/main/java/com/morningtider/spk/build/toolchain/LanguageRules.java)写入 `spk_language_rules`。普通预设保留原派发协议。扩展预设在步骤锁中记录 `preset:custom:工具名:探测方式`，以协议 17 下发，Worker 严格校验命令名称、架构和唯一工具版本。扩展预设不申请公共工具下载权限。更新平台时需同时更新实际接单的 Worker。新增公共镜像下载协议、特殊编译器解析器或依赖解析器仍需要实现和测试对应能力。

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

[配方映射](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml)的 `findStages` 保留预设标记供平台复核，`findTaskStages` 在派发时过滤普通预设的工具锁，保留扩展工具的探测方式和版本锁供 Worker 校验。Worker 按已锁定的镜像和资源边界执行该预设，不能据此获得额外公共下载权限。公共工具链使用协议 17，脚本和 BuildKit 客户端工具锁分别使用 19、20。节点支持范围见[领取能力](../operations/worker.md#领取能力)。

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
| 脚本执行环境 | 使用本地已审批镜像，探测 Bash、命令中使用的 Git 与 Python，以及 BuildKit 步骤的 Docker 和 Buildx。 | 每次运行在执行脚本前复核。先核验原始镜像，工具不满足时仅允许按冻结的项目授权适配。未通过核验时停止。 |
| 构建容器 | 读取固定提交中的 Dockerfile、脚本同目录的 Dockerfile 和内嵌的 FROM，识别字面量 ARG、镜像摘要和多阶段别名。 | 单一明确的 Node.js 或 Python 镜像版本与工作目录清单的简单数字范围无交集时停止。复杂范围、多版本、动态引用交给已审批构建脚本处理。 |
| DSM 运行环境 | 根据 SPK 的 INFO、目标机型及实际可见目录核验套件及传递依赖。 | 找不到匹配项时阻止发布。构建容器的 Node.js 或 Python 版本不能证明设备上的运行依赖可用。 |

在「项目构建环境」可查看客户端版本和基础镜像声明，完整上下文见「准备并核验工具链」日志。镜像标签是声明值，实际编译器版本以容器的构建日志为准。复用上游发行包的步骤会核验文件和归档，无需额外选择编译器。自定义脚本自行管理下载和安装过程，平台不会自动改写既有脚本的安装命令或替换上游固定的镜像。

### 预检与项目环境授权

[项目环境授权](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildEnvironmentServiceImpl.java)用于有客户端工具锁的 `script` 和 `buildkit` 步骤。它与接入时选择公共工具链、自动复核并派生配方修订分别执行。管理员通过 `GET /api/admin/toolchains/projects/{projectId}/environment` 读取配置，`PUT` 带原 `revision` 保存完整授权。旧项目从修订 0、关闭状态开始。非法配置、并发冲突和项目不存在分别返回 `0040141`、`0040142`、`0040143`。冲突时须先读取新修订。页面操作见[项目环境适配](../operations/worker.md#工具缺失或版本不符时)。

| 字段 | 授权范围 |
| --- | --- |
| `enabled`、`baseImage`、`candidates` | 启用时指定一个原始镜像 ID 和最多 32 个有序、互异的候选 ID。未授权自动目录时至少提供一个候选 ID。均为 `sha256:` 加 64 位小写十六进制字符，原始 ID 不得重复列入候选。 |
| `catalog.sources` | 可选的候选 ID 到仓库摘要引用的映射，例如 `registry.example.com/team/runner@sha256:<清单摘要>`。仓库必须在允许列表中。执行机按清单摘要拉取，再核对本地 ID 和架构。 |
| `catalog.requirements` | 最多 32 项。可用 `{"node":">=24 <25","lib:openssl":">=3","tool:protoc":"*"}`。按相同原始 ID 命中的每一步都要满足。工具名、版本表达式仅作数据。 |
| `catalog.allowUpgrade` | 仅当附加要求或识别出的清单要求排除已锁版本，才允许本次用更高的实测版本替换相应工具锁。禁止降级。Bash、Git、Docker、Buildx 保留原锁。 |
| `catalog.autoResolve` | 从[后台同步目录](../../server/src/main/java/com/morningtider/spk/build/toolchain/RunnerDirectory.java)按任务架构冻结可信摘要。必须同时开启真实试构建。客户端不能提交 `resolved` 和 `scope` 来指定自动候选。 |
| `catalog.trialBuild` | 使用[项目试构建](../../worker/sspks/build/sspks_project_trial.py)验证切换后的实际步骤和产物。原环境满足时仍执行正常构建并回传检查记录。 |
| `catalog.adaptDockerfile` | 同时要求自动匹配、允许升级和真实试构建。[临时副本](../../worker/sspks/build/sspks_dockerfile.py)只替换可验证的同仓库、同变体基础镜像。 |
| `generate` | 没有单一兼容候选时允许基于当前镜像组合工具。它与允许升级、允许远程下载分别授权。 |

未带 `catalog` 的旧配置仍使用原候选列表，不增加版本要求、升级或首次下载授权。新任务入队时仅为存在适用客户端步骤的项目冻结计划，授权修订参与任务去重。`spk_task_environment_plans` 为 HTTP Worker 和 Java 本地调度提供同一快照。已创建的任务重试仍读原计划。单独组包不创建计划，回放不下发适配授权。派发时若服务端已关闭公共工具链或任一候选来源失去仓库授权，清空整份 `sources`，保留候选 ID、工具要求和升级开关。

#### 从工具要求到执行证据

1. [镜像检查](../../worker/sspks/build/sspks_steps.py)先确认原始固定输入。缺失时只能[恢复同一身份](../../worker/sspks/sources/sspks_image_recovery.py)。本地 ID 依次核对备份和离线归档，均缺失才按已经准备的来源重新拉取。镜像架构或身份不符时停止。备份失败不影响已核验的本地镜像。
2. [Worker 预检](../../worker/sspks/build/sspks_environment.py)核对原锁及[附加要求](../../worker/sspks/build/sspks_catalog.py)。普通 Shell 步骤还会从固定源码[提取直接调用的工具和清单约束](../../worker/sspks/build/sspks_requirements.py)。每步最多检查 12 个可定位的目录，支持字面量相对路径的 `cd`。动态命令、被调用脚本内部和 Dockerfile 构建阶段不能据此推断。BuildKit 仅适配客户端。
3. 原始环境满足要求时保留它。否则按顺序检查候选 ID，缺失时先尝试同 ID 恢复，手动候选另有 `catalog.sources` 授权才可首次按摘要下载。自动候选须来自任务快照，每种缺失工具最多尝试三个不同摘要。Worker 还会检查本机公共工具链开关、允许的仓库和目标架构。可识别的临时 Docker 错误和仓库超时在同一截止时间内按 `maxAttempts`、`backoff` 有限重试，默认总共 3 次尝试。校验失败不能以重试放宽约束。
4. 单一候选通过隔离试构建后选用 `DIRECT`。否则仅在允许组合且提供的工具覆盖全部缺口时尝试 `COMPOSED`，再次核对镜像、完整要求和合成样例。无法满足时停止，项目脚本不会作为探测或重试命令。允许升级时本次执行的步骤副本记录新的实测锁，原审批修订与公共镜像保持原样。
5. 有授权的任务回传产物时，服务端通过[执行证据](../../server/src/main/java/com/morningtider/spk/build/support/BuildEnvironmentEvidence.java)逐步核对实测 ID、产物步骤及 `prepare-toolchain` 中的选择记录。替代来源越界、缺证、重复选择或 ID 不符时拒绝结果。`GET /api/admin/toolchains/tasks/{taskId}` 的 `environmentEvents` 只提取固定格式诊断，包括恢复、实测差异、升级和选择记录，去重后最多 64 条。日志截断时对照同一次执行的完整记录。

#### 清单、版本及组合边界

| 脚本中的直接调用 | 预检读取的部分声明 |
| --- | --- |
| Node.js、npm、npx、pnpm、Yarn、Bun、Deno | `package.json` 的 `engines` 和适用的 `packageManager`、`.nvmrc` 等版本文件 |
| Python、Go、Rust 或 Cargo | `pyproject.toml` 的 `requires-python` 或 Poetry 声明、`go.mod` 的 `go` 和 `toolchain`、`Cargo.toml` 的 `rust-version` 及数字版 Rust 工具链文件 |
| JDK、Maven、Gradle、.NET、PHP、CMake | `pom.xml`、Gradle 的字面量工具版本、`global.json`、`composer.json`、`CMakeLists.txt` |
| GCC、Clang、Zig、Ruby、Perl、Lua、Swift、Dart 等 | 探测对应程序，可识别时读取同目录的 `.tool-versions` 或专用版本文件。也可在授权中追加要求。 |

[版本匹配](../../worker/sspks/build/sspks_versions.py)采用一至四段数字版本。`3.12` 匹配该版本系列，`==3.12.0` 指定具体数值，逗号或空格表示同时满足，`||` 表示可选分支。每个独立来源的约束都须满足。`*` 仍要求探测到数字版本。无法解析的区间不能授权切换。`python` 对应 `python3`，`python_cmd` 对应 `python`。额外的 `lib:名称` 通过 `pkg-config --modversion` 读取，`tool:名称` 仅允许可执行文件的 `--version`，不接受自定义探测脚本。

[工具组合程序](../../worker/sspks/build/sspks_trial.py)在未启动的临时容器之间复制目录。Node.js 和 Python 使用各自来源镜像的 `/usr/local`，Go 用 `/usr/local/go`，JDK 用 `/opt/java/openjdk`，.NET 用 `/usr/share/dotnet`。其他编译器或系统库可由包含 `/opt/sspks-kit` 的可信候选提供，来源镜像本身也须能探测到对应工具。可迁移工具包将命令放入 `bin`，头文件放入 `include`，运行库放入 `lib` 或 `lib64`，`.pc` 文件放入 `lib/pkgconfig`、`lib64/pkgconfig` 或 `share/pkgconfig`。Worker 在目标镜像的 `/opt/sspks-tools` 下分别存放，配置搜索路径并登记创建任务。不同 ABI、不可迁移的绝对路径或缺少运行库仍可能导致失败。

工具探测和合成样例容器断网、禁用拉取、只读根文件系统，不挂载项目源码。按工具运行 Worker 自带的合成样例，如 Java、Go、Rust 和 C/C++ 的最小编译，以及 Python 语法编译。仅有版本探测的扩展命令和系统库不自动生成专用样例。[真实项目试构建](../operations/project-adaptation.md)使用独立工作目录及原步骤的资源与网络限制。执行机重新验证可复用环境，失败后最多回退一次，服务端核对切换证据和试构建结果。设备验收仍需按原流程执行。

### 版本锁和 Docker 资源

`GET /api/admin/toolchains` 的 `locks[].status` 由[配方映射](../../server/src/main/resources/mapper/build/BuildPipelineMapper.xml)计算。项目已删除时标为 `PROJECT_DELETED`。现有编排或已启用自动化仍引用时标为 `CURRENT`。项目不再有对应编排时标为 `WORKFLOW_DELETED`，其他旧修订标为 `HISTORY`。旧响应缺少状态时工作台显示「状态未提供」。镜像分组仅用于展示，不能按该列表的条数判断资源是否空闲。

管理员通过 `GET /api/admin/build-images/lifecycle` 读取全库引用和受管主机最近一次采样。[引用查询](../../server/src/main/resources/mapper/build/BuildImageLifecycleMapper.xml)同时检查历史修订、任务快照、执行证据、预设、模板、审批输入及项目环境授权。[主机采集](../../worker/sspks/runtime/sspks_inventory.py)按池和实例确认容器归属，按本地使用记录核对镜像。Docker 每批查询 64 个容器或镜像，所有批次完成后一次上报。超过 48 KiB 的快照用 gzip 和 Base64 传输，原始数据超过 8 MiB 或编码后超过 1 MiB 时只报 `PARTIAL`。采集异常标为 `UNAVAILABLE`。任一登记主机缺测、采样或心跳超过两分钟、数据不完整都会阻止回收。平台重启后等待新的采样，不能沿用重启前的主机状态。

项目的 `containerDetails` 只包含完整采样中归属明确的容器，返回容器和镜像 ID、角色、状态及可选任务 ID。空数组表示没有容器，`null` 表示缺测。项目的 `cacheHits`、`cacheMisses` 来自[构建日志指标](../../server/src/main/java/com/morningtider/spk/build/dto/BuildLogMetrics.java)，按任务最后一次有记录的日志预览汇总 BuildKit 步骤。没有可统计步骤时返回 `null`。采样失效时仍能查看历史日志统计。镜像大小和备份大小按本机容器或使用记录中的项目归属累计，同一台主机的一份镜像对每个相关项目各计一次。BuildKit 后台镜像即使空闲也保留登记并受保护。占用总和不能作为预计可回收量。

管理员确认后，`POST /api/admin/build-images/lifecycle/reclaim` 只接受预览中的单个 `image`、`actualImageId` 和 `preparedAt`。受管试构建镜像须按本地完整 ID 指定，并核对最后使用时间。[回收服务](../../server/src/main/java/com/morningtider/spk/build/service/impl/BuildImageLifecycleServiceImpl.java)在入队和派发时分别复核归属和引用。预览失效或重新出现占用时，拒绝提交或标记受阻。归属主机还会复核工作区锁、使用记录、标签、备份、容器和短期授权，再按 ID 非强制删除，保留父层。

`QUEUED`、`DISPATCHED` 分别表示排队和已派发。每次有效上报最多从该池、该主机的队首派发一个目标，派发授权有效 10 秒。仅当前主机匹配的指令回执能确认 `SUCCEEDED`、`BLOCKED` 或 `FAILED`。上报失败时复用同一回执，重复回执不能重新执行删除。排队或派发状态超过 5 分钟未获确认则显示 `EXPIRED`，此时实际结果未知，需要重新核对主机。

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
mvn -f server/pom.xml -Dtest=BuildEnvironmentTest,BuildImageLifecycleTest test
(cd worker && python3 -B -m unittest tests.test_environment_adaptation tests.test_environment_requirements tests.test_trusted_catalog tests.test_image_recovery tests.test_oci_recovery tests.test_docker_inventory)
(cd web && npm run typecheck && npm test)
python3 -B tools/docs/check-links.py
```

另有一个可选的本机 Docker 检查。在隔离测试机准备可信的 `public.ecr.aws/docker/library/python:3.12-slim-bookworm` 后，在仓库根目录运行 `(cd worker && SPK_TEST_ENVIRONMENT_DOCKER=1 python3 -B -m unittest tests.test_environment_docker)`。用例从本机镜像生成两份各缺一种工具的临时环境，验证无授权停止、有授权组合、断网试编译、备份与同 ID 恢复。测试进程将时钟模拟推进八天，验证受管回收与重复请求保护。只清理自己创建并核验过的临时镜像，不拉取外部镜像。

按[浏览器检查说明](../../web/README.md)准备 Playwright 和 Chromium 后，从仓库根目录运行 `(cd web && node tests/browser/build-environment.mjs)`。用离线模拟响应检查镜像分组、键盘和触屏筛选、回收取消与确认、项目授权、刷新保留草稿及窄屏布局。主机恢复和实际删除另按[发行检查](../releases/README.md#项目环境与镜像回收)在隔离环境验证。

这些检查不能证明指定出口能访问真实站点。上线前应另外验证目标平台的在线预览、强制检测、空缓存拉取、重复构建和断网复用。使用隔离项目，分别记录目录响应、实际下载、构建产物与发布检查结果。历史样本和覆盖边界见[离线回归记录](../archive/automatic-regression.md)和[原始失败输入复测](../archive/automatic-regression.md#原始失败输入复测)。

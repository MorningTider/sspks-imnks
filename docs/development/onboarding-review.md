# 从陌生仓库到自动验收草稿

[开发与验证](README.md) · [自动构建与工具链](automatic-build.md) · [项目配置](../projects/configuration.md) · [自动验收](../verification/automatic-acceptance.md)

## 维护者操作

1. 在「上游资源」检查仓库和目标架构。只想查看证据时，先保存项目并检测版本，再分析当前提交。点击「自动接入」有可能直接创建流水线并安排首次运行。
2. 在分析结果或接入设置查看工作目录、构建模板、工具约束、产物和启停命令。遇到「启用前需要确认」，先处理缺少的声明、子模块或服务配置。多个编译步骤要合并时进入流水线编排，为每一步选择环境和组包路径。
3. 展开「验收建议」，逐组检查依据。点击「查看自动验收策略」会转到同一项目，并关闭接入对话框。先记下尚未保存的修改。
4. 在「验收策略」点击「读取仓库建议」。页面按当前已检测的提交读取已存分析。只勾选需要强制覆盖的检查，点击「将所选必测项加入草稿」。端口、数据路径、依赖服务和接口请求需另行配置。草稿保留已有必测项、验收模式和其他设置。
5. 核对策略后显式保存。已保存策略作用于该项目，后续版本仍需留意接口和依赖变化。运行时以制品验收证据为准。任何真实套件发布都要通过流水线已有的门禁。

## 决策过程

```mermaid
sequenceDiagram
    actor U as 维护者
    participant W as 工作台
    participant G as 上游分析服务
    participant A as 自动验收
    U->>W: 选择项目和提交
    W->>G: 分析固定提交
    G-->>W: 目录、工具、入口、容器声明和未确认项
    W->>W: 匹配构建环境与组包配方
    alt 扫描不完整或存在歧义
        W-->>U: 展示待确认项或转到编排
    else 快速接入满足全部既有条件
        W->>G: 初始化流水线并安排首次运行
    end
    U->>W: 在验收策略读取仓库建议
    W->>G: 获取已检测版本和同一提交的分析
    G-->>W: 已存分析或不可用原因
    U->>W: 勾选必测项并合入草稿
    U->>W: 核对参数并保存
    W->>A: 提交项目策略
```

| 仓库证据 | 接入和验收建议 | 仍需核对 |
| --- | --- | --- |
| 已读 `go.mod` 同目录的普通 `main.go` 中有 `package main` 和 `func main()` | 在唯一 Go 模板且无其他检查项时建议 `./dist/app`。有入口线索时建议进程和重启检查。 | 命令行程序能否常驻。遇到构建标签、签名前的块注释或原始字符串会保守地要求复核。其他文件名或 `cmd/` 子目录的程序要手选目标。 |
| Git 子模块、多种技术栈或构建目录缺少可用模板 | 先核对是否需要归档、多个构建步骤和产物合并，跳过快速自动启用。 | 平台只报告子模块数量，不跟随其 URL。技术栈提示忽略顶层示例、测试和文档目录。 |
| 容器端口、挂载、依赖 | 建议 TCP、文件、备份、升级或依赖服务检查。单独的 UDP 声明不会推荐 TCP。Dockerfile 的构建阶段名不会触发进程检查建议。 | 核实应用实际协议、可写目录和服务版本，另行检查容器卷与外部数据。 |
| 根目录 `openapi` 或 `swagger` 文件，扩展名为 `json`、`yaml` 或 `yml` | 建议 HTTP 和接口检查。这里只读取文件名。 | 确认文档对应当前制品，按实际接口设置无副作用的请求与断言。 |
| 任意 SPK | 建议检查包结构和兼容性。 | 无入口证据时仍需补齐服务运行方案。 |

快速接入的建议可以包含当次选中配方的启动命令和端口。验收页只从已保存的仓库声明重新推导建议，不读取未保存的接入表单。旧报告缺少子模块计数或 Go 入口证据时，重新分析当前提交即可更新。切换项目、缺少分析、提交不符或最近分析失败时，工作台不会把旧建议合入草稿。

## 代码和回归入口

- [读取受限文件](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/HttpsGitVersionLookup.java)和[生成报告](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/UpstreamAnalysisServiceImpl.java)复用固定提交。Go 源文件仅用于提取入口标记，正文不进入分析报告。
- [配方候选](../../web/src/utils/recipeCandidates.ts)、[接入复核](../../web/src/utils/onboardingReview.ts)和[接入页面](../../web/src/components/ProjectAutomation.vue)分别负责配方生成、证据归类和是否允许快速启用。客户端的确认框提供操作提示。服务端继续检查项目状态、权限、目标和修订。
- [读取和合并建议](../../web/src/components/SuggestedChecks.vue)只通过 GET 读取已保存的候选版本与分析。合并前解析当前策略并对必测模块去重。无效 JSON 留给维护者修正。
- 在 `server` 目录执行 `mvn -Dtest=ToolDeclarationsTest,ContainerAutomationTest,BuildLocationTest,AutomaticToolchainFlowTest test`。在 `web` 目录执行 `node --test tests/upstreamMonitors.test.mjs tests/autoAcceptance.test.mjs` 和 `npm run typecheck`。

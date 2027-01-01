# 项目接入与流水线

[手册首页](../README.md) · [第一条流水线](usage.md) · [节点和调度参考](configuration.md) · [故障排查](../operations/troubleshooting.md)

## 按输入选择入口

| 输入 | 工作台操作 | 保存前核对 |
| --- | --- | --- |
| 仅用公开 GitHub 地址验证应用 | [新建自动验证流水线](automatic-verification.md) | 自动取源、选入口、构建、组包和包内运行，产物仅验证 |
| [GitHub、GitLab、Gitee、Forgejo 和通用 Git](git-forges.md) | 「上游资源 → Git 项目配置」预览版本，选择自动接入或手工编排 | Tag、Release 或分支解析出的提交，目标架构、运行环境和发布方式 |
| 多个公开仓库 | [批量登记版本检查](usage.md#批量登记版本检查)，预览后逐项登记和分析 | 清单只启用定时检测。已有项目保持原配置，分析失败的项目可在本批次重试 |
| 已有定时版本检查 | 在项目行打开[接入设置](usage.md#从版本检查转为发布流水线)，选择源码构建或 Release 成品 | 沿用原检查时间，工作台默认人工审批。确认启用后首次运行立即入队 |
| 固定提交或私有仓库 | 创建 Git 项目或资源修订，按仓库主机配置[凭证](configuration.md#github-版本查询与限流) | API 版本查询和 Git 拉取分别测试，凭证不写入脚本 |
| Release 中已有正式 SPK | [选择成品路径](usage.md#选择接入方式)，筛选附件并绑定校验 | 包 ID、版本、架构和附件摘要，原包的菜单和升级脚本是否满足要求 |
| 本地应用目录或归档 | [创建独立流水线](usage.md#没有-git-仓库时构建-spk)，提供应用归档，配置生成 SPK 节点 | 可执行权限、入口、持久化目录和运行依赖 |
| 已有项目或流程声明 | 从[模板库](workflow-library.md)复用，或用[Git 导入和同步](workflow-git.md) | 在目标项目重新绑定凭证、修订、设备和发布目标 |

## 自动识别后还缺配置怎么办

先看[自动识别的覆盖范围](../verification/automatic-acceptance.md#只提供-git-地址能走到哪一步)。构建命令、目录、镜像、锁文件和服务入口属于项目配置。优先补在节点或复用的模板修订中。缺少工具或依赖时，检查[执行环境](../operations/worker.md)和[依赖准备](../operations/automatic-dependencies.md)。同类项目可在[节点库](configuration.md#用节点库扩展-git-自动接入)维护匹配与推荐规则。

脚本步骤可引用[固定输入](../operations/resources.md#在脚本节点声明输入)。涉及数据库、业务读写和升级时，为需要保证的行为配置[验收要求](../verification/README.md)。只有现有协议无法表达所需检查时，才考虑[扩展平台能力](../development/README.md)。

## 从一次试跑过渡到自动发布

1. 给参与者分配[项目与测试设备权限](project-access.md)，用独立测试目标跑通源码、构建、组包和校验。可对照 [Spring Boot](../../examples/spring-boot/README.md) 或[预编译程序](../../examples/precompiled-binary/README.md)样例。
2. 记录版本、提交、运行与产物摘要。需要修改构建脚本时，先在[试构建](recipe-replay.md)验证，再审批修订、重新绑定并启动新运行。重试原运行会沿用原快照。
3. 设置[兼容性和审批](configuration.md#兼容性和审批)。确认只有通过分支连到发布节点，目标是预期的[渠道和套件源](../platform/README.md)。
4. 启用[定时触发](configuration.md#定时触发)，确认下次检查时刻和[版本检测策略](configuration.md#版本检测策略)。检查记录、执行状态与发布结果分别核对。相同版本失败后，参阅[补试条件](../operations/resources.md#同一版本失败后如何处理)。

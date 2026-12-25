# 五个已有项目的离线回归

本轮检查了五份既有升级策略。五份都能通过当前 Worker 组包和副本处理测试。缺少五条流水线的完整审批修订与对应的构建输入，因此不能据此判断它们可以从上游源码直接构建、发布或在真实 NAS 上升级。

## 本地材料与结果

| 项目 | 使用的本地材料 | 验证结果 |
| --- | --- | --- |
| BookOrbit | 升级策略、本地 Git 提交中的清单、锁文件和 DSM 文件 | 识别 Node.js 和 pnpm 的三条版本要求。按应用归档布局装入 7 份原始 DSM 脚本、配置和图标，在模拟 amd64 负载上组包并逐份核对脚本字节。通过。 |
| Emby | 升级策略、原始 INFO 和服务脚本 | 空缺 INFO 所声明的菜单配置时正确拒绝组包。按声明补入模拟菜单配置与 amd64 负载后通过，包内 INFO 和原服务脚本保持原样。未验证真实菜单入口。 |
| MoviePilot | 升级策略、已有依赖声明和公开目录快照 | 群晖目录解析器和版本规则能匹配 3 项直接依赖、2 项间接依赖。仅复核目录中记录的版本，未请求下载或运行发布审批。 |
| qBittorrent | 升级策略 | 在模拟文件和服务响应下验证托管副本的保留与清理。缺少构建修订、源码快照和应用归档。 |
| 思源笔记 | 升级策略 | 在模拟归档下验证对脚本生成副本的追踪、保留与清理。缺少构建修订、源码快照和应用归档。 |

BookOrbit 的 pnpm v9 锁文件包含两个 YAML 文档。原解析器只读到第一段的 17 项。修正后解析出两段共 1,969 项，与清单的解析记录数一致。按系统和 CPU 筛选后，Linux amd64、arm64 各有 1,752 项，其中各有 28 项仅出现在本架构。测试在请求仓库元数据之前中止。这里的数量只说明锁文件识别和目标筛选结果，尚未验证真实软件源、依赖下载和安装。

## 复测五份策略

准备仓库外的独立策略 JSON，每份只含组包配置中的升级策略。不要将真实配置、修订、凭证或构建产物提交到仓库。在仓库根目录用 Python 3.11 或更新版本运行[离线回归脚本](../worker/tests/legacy_policy_smoke.py)。

```sh
python3.12 -B worker/tests/legacy_policy_smoke.py "$HOME/policies/"*.json
```

脚本按参数顺序输出编号和结果。任一项失败会返回非零状态。只接受旧版文件快照和脚本副本策略。数据库策略、扩展生命周期和自动恢复需要单独测试。脚本不执行应用代码，不访问真实仓库、NAS 或工作台。

1. 用模拟的旧版组包修订验证只有清理开关时会拒绝组包。通过现有[迁移工具](lifecycle-migration.md)的修订选择和草稿生成逻辑加入待测策略，核对原审批不会随草稿复制。
2. 给每份策略分别提供模拟 amd64 和 arm64 的 ELF 文件，用 Worker 的应用归档入口生成 SPK。每个目标在两个独立工作目录各组包一次，检查原生架构、元数据、升级脚本语法，以及同一输入两次组包的摘要是否一致。共 20 次组包，10 组摘要一致。没有执行这些 ELF 文件或开展跨架构编译。
3. 在临时目录创建模拟业务文件和无关备份。使用 Worker 生命周期函数处理文件快照，或按策略模拟原脚本生成归档、文本指针和 JSON 指针。主机预检、服务状态和 HTTP 响应由测试替身提供。开启清理后，启动检查失败和修订不匹配都会保留副本，匹配的修订通过检查后清理本次副本。关闭清理后保留副本。两种模式均核对原数据和无关备份没有变化。

## 配套回归

以下用例另用临时仓库、模拟软件源和独立缓存检查首次准备、重复使用、按项目和架构隔离、生命周期和修订迁移。本轮使用 Python 3.12，35 项 Worker 测试和 7 项迁移测试通过。

```sh
(
  cd worker &&
  python3.12 -B -m unittest test_upgrade test_worker_architecture \
    test_auto_dependencies.AutoDependenciesTest.test_npm_uses_pinned_tree_and_rechecks_cache \
    test_auto_dependencies.AutoDependenciesTest.test_cache_is_isolated_by_project_and_target \
    test_auto_dependencies.AutoDependenciesTest.test_pnpm_metadata_and_yarn_mirror
)
(cd deploy && python3.12 -B -m unittest test_sspks_lifecycle_migration)
```

## 实机与完整构建验收

要验证实际修订，需要在隔离 Worker 上用同一提交、已审批配方和锁定输入分别执行空缓存、热缓存和升级构建，核对两种目标架构的真实产物。发布前应再次检查[公开依赖可用性](dependency-availability.md)。真实服务启动、菜单注册、数据保留、备份恢复和签名验证要在单独授权的测试 DSM 上验收。本轮未操作生产设备，也未更改线上流水线。

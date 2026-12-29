# 项目接入示例

[项目手册](../docs/projects/README.md) · [开发规范](../AGENTS.md)

| 手头的输入 | 选择的样例 | 负责的工作 |
| --- | --- | --- |
| Java 源码 | [Spring Boot](spring-boot/README.md) | 准备依赖、构建应用并配置运行入口 |
| Linux 发行附件 | [预编译程序](precompiled-binary/README.md) | 从已验证的归档生成应用目录 |
| 自带打包脚本的测试仓库 | [仓库脚本](repository-script/README.md) | 检查 Worker 出包与回传路径 |
| 多个公开 Git 仓库 | [批量监控与接入评估](upstream-monitors/README.md) | 预览版本检查计划，核对候选提交和后续组包要求 |

示例独立于运行时和正式发布。复用前核对授权、固定输入摘要、目标架构、运行依赖、数据目录与升级验收要求。项目差异保存在项目配置、受审节点或独立仓库中。

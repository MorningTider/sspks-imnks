# 开发与验证

[手册首页](../README.md) · [工程规范](../../AGENTS.md) · [架构与代码入口](architecture.md) · [启动开发环境](../getting-started/quickstart.md)

## 先找到负责的模块

| 改动 | 入口与验证 |
| --- | --- |
| 后端 API、认证、调度与制品状态 | [服务端](../../server/README.md) · [页面到实现的映射](architecture.md#从页面找到实现) · [SQLite 表](architecture.md#数据和配置) |
| 工作台菜单、表单与流程图 | [前端](../../web/README.md) · [实际菜单说明](../README.md#按工作台菜单查找) |
| 构建、执行资源、组包或隔离验收 | [Worker](../../worker/README.md) · [运行文件清单](../../worker/runtime.list) · [受管池](../operations/resources.md#接入受管实例池) |
| 发行文件和升级 | [部署方式](../operations/operations.md) · [发版核对](../releases/README.md) |

接入一个项目时，先判断已有模板、节点参数或可信验收声明能否覆盖。版本来源、目录、镜像、接口和业务样本属于配置。只有协议能力不足时才扩展运行代码，并为已有行为、另一套参数与失败路径准备测试。参考[自动构建范围](automatic-build.md)、[项目接入](../projects/README.md)和[原生升级协议](../verification/schema-verification.md)。

## 在提交前复核

先按[环境说明](architecture.md#构建和测试)准备 Java、Node.js、Python 和依赖，在 `web/` 下执行 `npm ci`。回到仓库根目录，执行 `bash tools/check.sh all` 运行本地检查。开发过程中可将 `all` 换成 `server`、`web`、`worker`、`deploy` 或 `docs`，也可给出多个模块，例如 `bash tools/check.sh docs deploy`。

1. 按[构建与测试](architecture.md#构建和测试)运行受影响模块的检查。变更 Worker 运行文件时，同步更新清单和两种发行包的校验。记录哪些测试需要额外设备、镜像或数据库。
2. 更新对应手册。每个主题从分区目录页进入，示例链接要指向仓库中实际存在的文件。移动目录时同步修改相对链接、命令和双语首页。
3. 在仓库根目录执行下列离线检查。链接检查验证本地文档、目录、标题、图片和操作命令使用的脚本路径，不访问外站，也不执行部署命令。

```sh
python3 -B tools/docs/check-links.py
python3 -B tools/docs/roadmap-progress.py --check-local
python3 -B -m unittest discover -s tools/docs
```

## 进度和历史

[四阶段清单](roadmap.md)记录任务编号、勾选与验收依据。[1.0 后续计划](v1-follow-up.md)列出待补的线上和设备验证。变更勾选与证据后可执行 `python3 -B tools/docs/roadmap-progress.py --update` 更新汇总。`--check-local` 只核对本地清单，现场测试仍需对应证据。过去的设计和单次实测保留在[历史资料](../archive/README.md)。

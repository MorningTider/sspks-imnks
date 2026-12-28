# Worker 开发与发行

根目录保留部署入口和运行清单。以 Python 3.12、Bash 和普通系统账号执行。模块按职责放在 `sspks/`，测试和合成样本放在 `tests/`。

| 目录 | 职责 |
| --- | --- |
| runtime | 领取、租约、进程、按需扩缩容与回收 |
| sources | 源码、镜像、下载、依赖和共享缓存 |
| build | 工具链、构建步骤与容器 |
| packaging、assets | SPK 组包、校验和图标 |
| acceptance | 隔离运行、应用探测、服务和报告 |
| upgrade | 生命周期、数据库、迁移验收、升级与恢复演练 |
| config | 可信验收声明和 DSM 架构映射 |

## 新项目如何接入

1. 在项目和流水线中配置版本来源、构建节点、权限、依赖、生命周期和验收策略。源码与产物只提供待验证的输入。
2. 复用受信协议时，可以在运维目录中增补两份声明。将该目录的真实绝对路径通过 `SPK_ACCEPTANCE_CONFIG` 分发给平台和所有 Worker。只允许运维人员写入，不能使用项目目录、软链接或任务传来的路径。两个文件都必须存在，没有新增内容的文件写 `{}`。在测试环境校验后同步更新，并重新加载相关进程。
3. [应用验收](../docs/upgrade-risk-review.md)通过 `acceptance-extensions.json` 的 `bindings` 关联 `profiles`。例如，已有队列服务协议兼容时可追加 `{"bindings":{"example-client":"queue"}}`。要验证不同接口，另建 profile 并声明请求、样本和断言。
4. [结构迁移验收](../docs/spk-workflow/schema-verification.md)通过 `upgrade-contracts.json` 的 `verifier` 关联 `migrations`。该协议目前面向带迁移日志的 PostgreSQL 应用。同一 ID 只能选一种附加验收入口。基础验收仍按项目策略执行。
5. 不覆盖内置规则，不根据套件名、仓库地址或业务字段选择代码路径。新协议须有明确的参数、证据及拒绝条件。参见[工程规范](../AGENTS.md)。

## 验证与发行

在仓库根目录运行以下命令。使用 Docker 集成开关前，应准备好隔离测试用的镜像和 Node.js 22。

```sh
python3 -B -m unittest discover -s worker
python3 -B -m unittest discover -s deploy -p 'test_worker*.py'
python3 -B -m unittest discover -s deploy -p test_upgrade_distribution.py
(cd worker && SSPKS_ACCEPTANCE_INTEGRATION=1 python3 -B -m unittest tests.test_acceptance tests.test_native_automation tests.test_probe_profiles)
```

新增运行文件时，同步更新按路径排序的 [runtime.list](runtime.list)。macOS 和 systemd 发行脚本按清单复制整个目录结构。服务端从同一目录打包规则和架构映射。安装后在平台 JAR 同级目录运行 `python3 -B sspks_upgrade_contract.py --check-runtime` 核对文件并逐条加载声明。切换前排空任务，回滚时使用同一批次的 JAR、Worker、配置和前端文件。

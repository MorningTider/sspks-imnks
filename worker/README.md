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

## 历史安装与参数修订

升级时先停止接单，保证平台与 Worker 使用同一份已核验的安装基线。存在历史绑定时，平台在领取前核对 Worker 的参数处理能力和两份文件摘要。独立 Worker 升级后再恢复接单。执行器只对本次任务使用平台批准的差异。修改参数请走[受信绑定审批](../docs/verification/trusted-bindings.md)，不要改写基线或把执行端临时文件配置到启动环境。任务运行期间如本套件修订变化，重新领取并验证后再提交。

## 新项目如何接入

1. 在项目和流水线中配置版本来源、构建节点、权限、依赖、生命周期和验收策略。源码与产物只提供待验证的输入。
2. 常规验收优先使用[平台模板](../docs/verification/templates.md)。需要[额外受信协议](../docs/verification/trusted-bindings.md)时，可以在运维目录中增补两份声明。将该目录的真实绝对路径通过 `SPK_ACCEPTANCE_CONFIG` 分发给平台和所有 Worker。只允许运维人员写入，不能使用项目目录、软链接或任务传来的路径。两个文件都必须存在，没有新增内容的文件写 `{}`。在测试环境校验后同步更新，并重新加载相关进程。
3. [应用验收](../docs/verification/upgrade-risk-review.md)通过 `acceptance-extensions.json` 的 `bindings` 关联 `profiles`。例如，在已安装 queue 规则且协议兼容时可追加 `{"bindings":{"example-client":"queue"}}`。要验证不同接口，另建 profile 并声明请求、样本和断言。
4. [结构迁移验收](../docs/verification/schema-verification.md)通过 `upgrade-contracts.json` 的 `verifier` 关联 `migrations`。该协议目前面向带迁移日志的 PostgreSQL 应用。同一 ID 只能选一种附加验收入口。基础验收仍按项目策略执行。
5. 不覆盖已迁入的规则，不根据套件名、仓库地址或业务字段选择代码路径。新协议须有明确的参数、证据及拒绝条件。参见[工程规范](../AGENTS.md)。

## 验证与发行

在仓库根目录运行以下命令。使用 Docker 集成开关前，应准备好隔离测试用的镜像和 Node.js 22。

```sh
python3 -B -m unittest discover -s worker
python3 -B -m unittest discover -s deploy -p 'test_worker*.py'
python3 -B -m unittest discover -s deploy -p test_upgrade_distribution.py
(cd worker && SSPKS_ACCEPTANCE_INTEGRATION=1 python3 -B -m unittest tests.test_acceptance tests.test_native_automation tests.test_probe_profiles)
```

新增运行文件时，同步更新按路径排序的 [runtime.list](runtime.list)。macOS 和 systemd 发行脚本按清单复制整个目录结构。服务端从同一目录打包空白基线和架构映射。升级时迁入旧安装声明。安装后在平台 JAR 同级目录运行 `python3 -B sspks_upgrade_contract.py --check-runtime` 核对文件并逐条加载声明。切换前排空任务，回滚时使用同一批次的 JAR、Worker、配置和前端文件。

## 进程和配置归属

[运行手册](../docs/operations/worker.md)列出工具、依赖与镜像要求。[资源与实例池](../docs/operations/resources.md)说明如何注册主机、设置常驻数量和最大实例数，以及观察排空。

| 入口 | 用途 | 应核对的结果 |
| --- | --- | --- |
| [build-worker.py](build-worker.py) | 领取任务或管理本机进程池 | 主机心跳、实例身份、租约和工作目录 |
| [build-spk.sh](build-spk.sh)、[build-application.sh](build-application.sh) | 准备输入并在指定构建环境执行步骤 | 固定提交、依赖摘要、工具链、退出码 |
| [package-spk.py](package-spk.py) | 将应用载荷及受审元数据组包 | INFO、脚本、图标及载荷目录 |
| [sspks_acceptance.py](sspks_acceptance.py) | 执行验收或验证策略 | 报告与制品摘要一致、必选检查全部有证据 |
| [sspks_upgrade_contract.py](sspks_upgrade_contract.py) | 在已暂存的发行目录校验安装契约 | 同目录应有 platform.jar，声明和验收器必须一致 |

固定池在部署时准备多个身份。受管池只需预先登记主机管理器。管理器根据平台返回的期望数创建执行进程，回收前先停止领取并等待执行结束。常驻数为零时，管理器仍需在线接收调度。销毁执行进程会释放对应进程资源，持久缓存、Docker 镜像、制品和审计记录按各自保留策略管理。实例数上限、全局并发上限和实际资源许可共同决定可领取数。

### 读懂每个 Worker 的用量

受管实例、固定池成员和独立 Worker 在预检及构建心跳中上报 Python 执行进程自身的 CPU 和常驻内存（RSS）。本机执行模式通过私有交换目录上报同样的读数。CPU 用满一个逻辑核为 100%，多线程可以超过 100%。RSS 只统计当前驻留在物理内存中的进程页面。子进程、构建容器和主机管理器都不计入这两项。排查构建负载时，还要查看任务容器和宿主机监控。

平台按执行账号保留最近 60 个有采样的分钟，每分钟以最后一份为准。固定池和独立轮询可能在同一账号下先后启动不同的进程。旧版 Worker 或采样失败时可能没有读数，零值表示确实采到了零。平台重启或注销受管身份后，该身份的进程趋势清空。详见[进程采样设计](../docs/development/worker-design.md#进程采样)。

## 排查与变更验证

1. 查看工作台中主机心跳、资源采样时间、期望数和实际数。没有任务时零实例可以是正常状态。若有任务却没有领取，核对架构、配额、排空标志和资源保护原因。
2. 在运行监控中选中正确的构建尝试，按阶段区分源码、依赖、镜像、构建、组包和验收错误。先看最后的失败命令与退出码，再定位上文的具体原因。
3. 修改池管理时，至少验证无任务、从零扩容、并发领取、资源紧张、失联、取消、缩容和再次唤醒。观察进程和实例身份变化，检查在途任务没有被提前终止。
4. 在仓库根目录执行 `bash tools/check.sh worker deploy`。发布时核对两个原生发行包的运行清单与摘要。原生包内的运行入口支持 Python 隔离模式，能在无仓库路径、无 PYTHONPATH 的环境中加载同目录模块。

### 什么时候单独运行冒烟检查

| 文件 | 使用条件和判断依据 |
| --- | --- |
| [recipe_smoke.py](tests/recipe_smoke.py) | 从仓库根目录运行 `python3 -B worker/tests/recipe_smoke.py`。需要 Docker Buildx。使用临时输入验证原生与 Compose 组包路径，两类输出均应为 PASS |
| [legacy_policy_smoke.py](tests/legacy_policy_smoke.py) | 迁移旧备份策略前，传入已脱敏的策略副本。逐份输出序号和 PASS 或 FAIL，失败时禁止切换原策略 |
| [compose_smoke.py](tests/compose_smoke.py) | 仅在隔离 Docker 测试机使用。先通过 SPK_BUILDKIT_IMAGE 和 SPK_TEST_CLIENT_IMAGE 固定本地镜像，按需启用 SPK_TEST_IMAGE_LOAD。检查组包后的镜像与卷声明，避免在生产节点加载测试镜像 |

这些脚本不进入部署包。常规回归通过 `unittest` 自动发现，只有需要额外输入或独立环境的检查才单独运行。

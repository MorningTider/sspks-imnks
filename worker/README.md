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

正式流水线的自动构建验证使用 `auto-verify` 模板。运维人员在执行端设置 `SPK_AUTO_VERIFY_CATALOG`，指向[可信执行镜像目录](../docs/operations/cold-delivery.md)的真实绝对路径。使用管理员维护的普通 JSON 文件，禁止组和其他用户写入。每种工具最多 16 个按顺序排列的固定候选，PHP 另需 Composer 的版本和摘要。目录不接受浮动镜像标签。流水线并发由平台调度，目录中的独立验证并发参数不影响正式任务。

具备该目录和 Python 3.11 以上完整运行依赖、目标为 `linux/amd64` 的 Worker 上报版本 21。同时具备受管 BuildKit 能力时上报 22。缺少目录时沿用原有能力和接单逻辑。升级前排空旧任务，再先升级服务端并核验 Worker。回退旧服务端前撤销该环境变量并确认没有自动验证任务在运行。

Worker 领取平台固定的公开 GitHub 分支或标签提交，在本次租约的隔离目录内取源、识别清单、按平台出口准备依赖，禁止复用共享源码和依赖缓存。拿到执行许可后，在离线容器构建，再组装带 `sspks_verification_only` 标志的 SPK。另起容器只挂载本次 SPK，运行包内检查。仅当检查完成且包摘要保持一致时，在 `validate-spk` 阶段提交包含提交号、摘要和本次运行凭据的 `SPK_AUTO_VERIFY` 记录。验证包拒绝安装和升级，不代表 DSM 上的服务安装、迁移或发布验收。

公开仓库可用 [独立 Worker 从零验证](../docs/operations/cold-delivery.md)。该命令不需要生产租约，输出仅用于隔离检查。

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

### 镜像预热与备用站

平台与同机 Worker 使用同一账号。在两个进程中设置 `SPK_NETWORK_CATALOG_DIR`，指向该账号独占的绝对路径，目录权限为 `0700`。在平台维护[仓库、镜像站和代理](../docs/operations/network.md)。保存后平台写入私有清单。每次领取预热或构建任务时，Worker 根据租约中的 `network.catalog` 读取对应的 `<SHA-256>.json`，核对属主、权限 `0600`、文件大小（最多 64 KiB）及内容摘要。并行任务各自使用领取时核验的版本。在途任务不受后续变更影响。

缺失或无权读取指定清单、配置与摘要不符、租约引用未知出口时，该任务会在联网前失败。检查两端共享路径和授权，修复后重新提交任务。未指定代理时继续沿用部署默认值。仅无清单摘要的旧租约沿用原来的仓库、镜像站和代理标识映射。旧部署可用 `SPK_TOOLCHAIN_MIRROR_FALLBACKS=east=west,west=east` 为已登记的站点指定单个备用。

手动预热可用版本标签，Worker 收到的仍是已固定摘要的镜像。受管模式下每个主站最多指定八个有序备用站。遇到连接故障、HTTP 429 或服务端 5xx 时，按顺序尝试下一个站点，保留原仓库路径、架构和摘要。每轮每站最多一次，共享剩余时间，不再展开备用站的备用列表。手动指定主机时会跳过没有仓库授权的备用站。缓存检查、执行与恢复遵循同一映射。认证、证书、架构或摘要错误不触发切换。

对于自动适配后需要更新的 Dockerfile 基础镜像，配置了备用站时，Worker 通过宿主机的 `docker buildx imagetools inspect --raw` 预检新清单并核对摘要。只有容器内安装了 Buildx 时，沿用主站。执行已开始后不重放脚本，也不改写其他 FROM 行。

### 依赖源与故障切换

在「构建环境 → 依赖源」维护可用仓库，再为各生态选择下载顺序和代理。Worker 能打开上面的私有目录时，才会通过 HTTP 声明 `dependencyCatalog=true`，本机交换模式则写入内容为 `1` 的 `dependency-catalog`。平台启用受管依赖源后，只把相应任务交给支持它的 Worker。

租约的 `dependencySources.catalog` 仍核对部署清单和 `SPK_DEPENDENCY_REPOSITORIES`。新增的 `managedCatalog` 指向同一私有目录中的 `<SHA-256>.json`，权限和大小限制与网络清单一致。旧清单核对部署授权。新版完整清单带 `format=2`，预置站、部署站和默认源由管理员统一维护。Worker 核验内容摘要、协议和来源，按生态解析默认源，禁止在缺失时私自回到原地址。当前修订缺失、被修改或引用停用项时，Worker 在构建前拒绝任务。新配置用于后续租约，在途任务保留原修订。没有该字段的旧租约沿用部署清单。

每组最多八条有序出口，共享步骤剩余时间。临时连接错误、超时、缺文件、限流和服务不可用时，Worker 丢弃未完成的下载，再按顺序尝试其他出口。认证、证书、跳转或完整性校验失败时立即停止。私仓凭据留在 Worker 的 `SPK_DEPENDENCY_AUTH_DIRECTORY`，按仓库标识和完整基址核对。锁文件明确绑定私仓时只使用该地址。NuGet 可单独设置包文件源，填写扁平容器的基址。未设置时沿用 NuGet V3 的出口。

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

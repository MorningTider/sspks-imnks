# 原生套件的 PostgreSQL 升级验收

[手册首页](../README.md) · [验收与设备](README.md)

[验收器](../../worker/sspks/upgrade/verify_schema_upgrade.py)使用[升级契约](../../worker/sspks/config/upgrade-contracts.json)中的套件 ID 选择 `verifier`，再从[验收配置](../../worker/sspks/config/acceptance-extensions.json)的 `migrations` 中查找同名规则。每次执行都必须指定套件 ID。多个套件可以引用同一份规则。

适用于能从升级日志追溯每条 SQL、在 PostgreSQL 账本记录摘要和时间戳、并提供原生服务控制器和升级回执的套件。支持 Linux amd64 和 arm64 运行环境。其他数据库协议、账本模型和生命周期接口需要相应的验收器。

## 如何接入

在 Worker 的受信任配置目录分发两个 JSON 文件。外置目录用绝对路径 `SPK_ACCEPTANCE_CONFIG` 指定。可以增加套件和规则，已有绑定及规则不得被不同的内容覆盖。构建源码、节点脚本和 SPK 不能提供验收器配置。服务端和 Worker 应使用同一份规则。

| 配置位置 | 验收器使用的内容 |
| --- | --- |
| 升级契约 | 迁移目录、元数据、策略、清单和回执在应用目录内的相对路径，数据库主版本及报告要求。 |
| `sourceArchive`、`sourceRecord`、`sourceChecks` | Git 归档、构建来源记录与必须精确匹配的属性。运行容器按 `sourceChecks.platform` 选择目标架构。 |
| `sourceMigrations`、`sourceTools`、`sourceHooks` | Git 归档中迁移、受检工具和升级钩子所在的目录。 |
| `journal` | 迁移目录中的相对路径 `path`，记录数组 `entries`，文件名、时间戳、序号对应的三个不同字段 `name`、`time`、`index`，以及脚本后缀 `suffix`。字段名由字母、数字、下划线组成，不能以数字开头。 |
| `ledger` | PostgreSQL 的 `schema`、`table` 和 `hash`、`timestamp`、`id` 列名。只支持标识符，不接受 SQL 表达式。 |
| `database`、`postgresMajor`、`extensions`、`initializeExtensions` | 临时库名、数据库主版本、镜像必备扩展与启动时创建的扩展。需创建的扩展必须出现在必备清单里。 |
| `databaseImage`、`runnerImage` | 受信任的本机镜像 ID。命令行传入值必须完全匹配，验收期间禁止拉取。 |
| `program`、`arguments`、`workingDirectory`、`migration`、`launch`、`controller` | 容器中的迁移、服务启动和原生控制器入口。 |
| `serviceConfig`、`env`、`directEnv`、`secrets` | 服务配置模板、环境变量与每次验收独立生成的临时密钥名。端口、数据库地址及凭证由隔离探测器提供。 |
| `http` | 在旧应用执行 `groups.seed`，保存 `preserve` 列出的值。在新应用执行 `groups.verify`，核对旧内容并写入新样本。`distinct` 对应的标识必须改变。 |
| `protection` | 健康检查、备份目录、指针与结果文件。多个必备文件时，用 `configEntry` 指定服务配置文件，`seedFiles` 提供其余要备份的文本样本。 |

## 原生升级协议 v1

Worker、隔离探测器和随包生成的 DSM 保护脚本共用[同一份协议定义](../../worker/sspks/upgrade/sspks_upgrade_protocol.py)。`protection.protocolVersion` 为整数 `1`，旧配置未填写时使用 v1。未知版本在验收前被拒绝。

- **服务配置**用 `protection.configEntry` 从 `requiredEntries` 指定 JSON 文件。只有一个必备文件时，可省略这个字段。多个必备文件必须明确选择，顺序不影响选择结果。演练按 `serviceConfig` 创建样本，`portField` 和 `environmentField` 指定端口及环境变量的顶层字段，默认是 `port` 和 `environment`。所有必备文件都要逐一比对。
- **控制器**由 `controller` 选择 Python 文件。v1 接收 `start|stop|status|supervise --root <应用目录> --state <状态目录>`。`status` 在运行时返回 0，停止后返回 1。生命周期钩子通过 DSM 的 `SYNOPKG_PKGDEST`、`SYNOPKG_PKGVAR` 和 `SYNOPKG_TEMP_LOGFILE` 接收路径。
- **旧版指纹**保存在 `pointer` 指向的 JSON 文件中，顶层字段由 `previousDigestField` 指定，默认是 `oldMigrationSha256`。必须是 64 位小写十六进制摘要。备份路径使用 `pointerField` 指定，支持用点分隔嵌套字段，目标必须位于指定的 `parent` 下。指针文件与回执文件应在 `optionalEntries` 中，允许首次升级前不存在历史记录。
- **回执**由 `result` 指定。v1 要求 `passed` 和 `databaseChecked` 均为布尔真。`sourceCommit`、`applicationMigrationSha256` 和 `verifiedMigrations` 必须匹配目标包。`previousMigrations` 和 `verifiedMigrations` 为整数，前者不得大于后者。`migrationsRun` 表示本轮是否补跑迁移，`schemaChanged` 表示旧版与目标的指纹是否不同。演练还要核对迁移前的确切条数。第二次执行时已达目标条数，必须没有再次执行迁移。任一条件失败都保留副本。

## 验收项与证据

`requirements` 必须包含 `postgresMajor`，其他可选项为 `databaseImage`、`runnerImage` 和 `sourceChecks`。报告从各次隔离数据库返回的版本、本机核对过的两个镜像 ID、实际核验的源码记录取值。仅写入声明的字段，逐项核对值与 JSON 类型。

`checks` 必须是非空、不重复的已支持项列表。验收器核对各起点的实际证据，报告只写入契约声明的项。删减报告项不会跳过底层迁移、故障重试、服务读写和账本校验。未知项、证据缺失或不匹配都会阻止通过。

| 验收项 | 对应证据 |
| --- | --- |
| `appendOnlySql` | 每个起点的日志条目、SQL 摘要和时间戳都是目标序列的完整前缀。 |
| `previousSchemaReviewed` | 实测记录覆盖选定的全部升级起点，逐项匹配指纹、版本、提交、文件汇总摘要和迁移条数。 |
| `isolatedPg<N>Migration` | 将 `<N>` 换成约定的 PostgreSQL 主版本号。核对隔离实例报告的主版本和最终账本。 |
| `interruptedRetry` | 至少一个起点实际注入迁移中断，所有增加迁移的起点均须验证回滚后重试。 |
| `healthCheck` | 旧版与新版均已通过健康检查，并在完成场景后确认服务存活。 |
| `isolatedHttpImports` | 两端均须完成写请求和带内容断言的读请求，从 HTTP 响应捕获标识，并核对新标识与旧标识不同。纯变量赋值不能充当读写证据。 |

## 生成迁移报告

在受信任的 Worker 宿主上使用 Python 3 标准库和本机 Docker 的 Unix 套接字运行。可设置 `DOCKER_HOST=unix:///Users/worker/.docker/run/docker.sock`。默认路径为 `unix:///var/run/docker.sock`。验收器拒绝远程套接字，不继承 Docker 上下文和代理设置，不向构建容器提供套接字。

1. `--stage` 指向完成架构筛选和权限调整的候选应用目录。清单记录文件摘要、大小、可执行标志和链接目标，排除清单自身、元数据及回执。候选目录不得带有旧报告。
2. 每个 `--previous-root` 指向已校验、解出的旧版 `package.tgz` 根目录，保留原始权限和链接。比对全部起点的迁移日志、SQL、源码和脚本。相同迁移指纹选择版本号最高的一份做实测。生成报告至少需要一个有新增迁移的起点。
3. `--source-commit` 和 `--package-version` 必须对应本次构建。新旧两端都要核对 Git 归档提交、源码摘要、迁移文件和受检工具。
4. 预先准备本机镜像，用 `docker image inspect` 核对 ID。数据库镜像需要官方入口脚本、psql、timeout 及 postgres 账号。应用镜像需要提供 Python 3 及套件运行环境。跨架构执行需有相应的模拟支持。

```sh
python3 -IB worker/sspks/upgrade/verify_schema_upgrade.py \
  --package "$PACKAGE" --stage "$CANDIDATE_PAYLOAD" \
  --previous-root "$RELEASED_PAYLOAD" \
  --source-commit "$APPROVED_SOURCE_COMMIT" \
  --package-version "$CANDIDATE_VERSION" \
  --pg-image "$DATABASE_IMAGE_ID" --runner-image "$RUNNER_IMAGE_ID" \
  --output "$REVIEW_DIR/schema-upgrade.json"
```

每个起点使用独立的临时数据库和应用状态目录，网络只开放回环接口。应用以非 root 身份运行，两端载荷和[探测器](../../worker/sspks/upgrade/native_probe.py)均只读挂载。旧应用完成迁移、健康检查并写入测试样本。跨结构升级时，在最后一条迁移账本插入处注入故障，借助数据库序列证明已触发，再核对失败后的账本与旧版完全一致。移除故障后执行目标迁移两次，每次核对摘要、时间戳和记录总数。启动新版并运行配置的 HTTP 校验。

全部检查通过且输入未变化后，才在载荷目录外新建报告。调用方将报告写入契约的 `receipt` 路径，把报告原始字节的 SHA-256 记入元数据的 `schemaUpgradeAcceptanceSha256`。数据库结构未变时直接运行交付验收。

收到 `SIGTERM` 时，验收器依次删除本次创建的应用、数据库容器。若宿主进程被强制终止，已启动的应用和数据库容器各有 30 分钟、35 分钟运行上限，到期退出并由 Docker 自动移除。

## 交付验收

用相同的载荷、历史包、提交、版本和镜像参数，将 `--output` 及其路径替换为 `--check-delivery`。启用原脚本备份自动清理时，再传入 `--protection-scripts "$METADATA/scripts"`。此目录由受信任的 Worker 生成，必须包含 `sspks-upgrade` 和 `sspks-original-start-stop-status`，只读挂载到容器。

1. 校验最终清单、源码、报告摘要及随包策略的离线结果。候选 Git 归档中的 `preupgrade` 和 `postupgrade` 必须是唯一的普通文件。在容器的 `/usr/bin/python3` 只读挂载解释器转发脚本，调用镜像的 `/usr/local/bin/python3`，钩子内容保持不变。
2. 创建断网的临时数据库和应用容器，执行旧包迁移，启动旧版控制器并写入样本。将 `SYNOPKG_PKGDEST` 指向旧版，运行候选包的原始 `preupgrade`，确认停服及账本未变。按新指针核对私有备份目录里的文件名、权限和原始字节。
3. 将 `SYNOPKG_PKGDEST` 切换到目标包，在同一状态目录执行两次原始 `postupgrade`。每次都独立查询账本、核对记录顺序和摘要，检查验收回执的提交、指纹和迁移条数。重复调用时应跳过已完成的迁移。启动新版，检查健康、状态、旧样本保留与新样本写入。
4. 传入保护脚本时，依次执行平台的 `preupgrade`、`capture`、`postupgrade`、`check`。复核本次备份、指针和待处理标记消失，当前服务配置及验收记录原样保留，DSM 临时日志无异常消息。未启用清理时核对备份仍在。

原生环境记录 `startup=native-start`，调用控制器的 `start`。仅当容器中 `/proc/1/exe` 指向 `/run/rosetta/rosetta` 时记录 `startup=rosetta-supervise`。此时应用进程的可执行文件路径也指向模拟器，验收器直接托管控制器的 `supervise` 子进程，检查健康、状态和退出结果。该模式未覆盖原生 `start` 对子进程可执行文件的身份核验。两种模式都保留原始套件和 DSM 进程校验逻辑。实际 DSM 安装、生产备份及数据恢复仍需单独验收。

在 `worker/` 下运行 `python3 -B -m unittest tests.test_verify_schema_upgrade -v` 检查独立配置、离线拒绝条件及容器清理。这些测试使用合成载荷和模拟容器，不能生成可发布的验收报告。

## 基线来源

Worker 从本机平台库只读查询已发布版本，并按入库大小和 SHA-256 校验基线安装包。本机 Java 执行器提供平台数据库与安装包路径。独立 Worker 使用 `SPK_UPGRADE_DATA_ROOT` 下的 `platform.db` 和 `artifacts/`，也可用 `SPK_UPGRADE_DATABASE` 和 `SPK_UPGRADE_ARTIFACTS` 分别指定可信只读副本。默认与依赖归档目录同级。基线不可读时中断组包，不能把缺库当成空库。发布前服务端使用自己的当前记录复核。

1. [组装阶段](../../worker/sspks/upgrade/sspks_upgrade_contract.py)在应用目录的临时副本上更新最终清单，对照 Git 归档核对迁移文件和升级脚本。源码里的报告不能代替本次验收。对每份旧包确认迁移历史。同一迁移指纹优先使用版本最高的实包。
2. 存在跨结构升级时，对所有起点运行上面的隔离验收，包括结构与目标相同的已发布版本。报告按起点记录实际迁移数量、版本、提交、文件摘要、中断重试结果和目标数量。只有跨结构路径需要注入迁移中断。
3. 只要存在历史包，Worker 就运行交付验收。先用契约指定的策略脚本确认两端指纹和数量一致、脚本接受报告、离线检查未操作数据库，再进行独立的真实数据库、升级钩子和服务读写演练。
4. 审批、发布和新分配已审核制品到渠道时，服务端独立核对构建来源、实际 SPK、清单、报告和可升级版本集合。已有发布记录不追溯变更。上线后要恢复调度或清理，仍需单独确认设备升级、数据可用性和排障材料留存。

## 历史样本的隔离回归记录

下列记录保留此前验证的证据与边界，只涵盖当时的样本和镜像。

`3.13.0-10101` 至 `10103` 为同一组 157 条迁移，`10107` 为 161 条。使用真实 `10103` 与 `10107` 的临时副本验证了迁移中断回滚、重试、重复执行、健康检查、旧样本读取及新样本上传。服务端拒绝原版 `10107`。仅在隔离目录生成报告，未回写已发布文件。

另用 `10107` 应用文件和 `synology-v3.13.0-r10108` 提交 `15af57cd5fdcba563a699505e71359740956fb68` 的源码归档、升级脚本建立禁用发布的临时测试目录。两组起点均通过 PostgreSQL 18 与随包脚本离线检查。该测试未重新编译应用，未生成可发布的 `10108`，未在 DSM 上执行安装。

上述临时组合在 Docker Desktop 的 Rosetta 模式下通过了 `10103` 跨结构及 `10107` 同结构交付验收。两组均核对了实际升级钩子、服务配置和历史记录备份、重复迁移检查、新旧书读写及自动清理。另以 `10107` 为起点验证了未启用清理时保留备份。

# BookOrbit 原生套件升级验收

在受信任的 Worker 宿主上调用 `verify_schema_upgrade.py`。脚本使用 Python 3 标准库和本机 Docker 的 Unix 套接字。只使用审批后已存在本机的完整镜像 ID，拒绝标签，禁止自动拉取镜像。构建容器无需接触 Docker 套接字。

Worker 可在启动时设置 `DOCKER_HOST=unix:///Users/worker/.docker/run/docker.sock`。路径须为本机绝对路径，未设置时使用 `unix:///var/run/docker.sock`。验收器不从临时 `HOME` 推断套接字，也不使用源码仓库、配方或 Docker 上下文提供的地址。远程协议会在调用 Docker 前被拒绝。

收到 `SIGTERM` 时，验收器按应用、数据库的顺序删除本次创建的容器。父进程应为清理预留时间。进程若被直接强制终止，已启动的应用容器和数据库容器各有 30 分钟、35 分钟运行上限，到期退出并由 Docker 自动移除。

1. `--stage` 指向最终待组包的应用目录。完成架构筛选和权限调整后，生成 `provenance/payload.inventory.json`，更新 `acceptance-build.json` 的 `payloadInventorySha256`。清单的 `files` 记录文件摘要、大小及可执行标志，链接记录目标。清单排除自身、`acceptance-build.json` 和 `schema-upgrade-acceptance.json`。目录中不能存在旧验收报告。
2. 每个 `--previous-root` 指向已校验并解出的旧版 `package.tgz` 根目录。保留原始文件权限和链接。脚本核对所有起点的迁移日志、SQL、源码归档、脚本和元数据。同一迁移指纹选择版本号最高的一份做实测。跨库验收至少需要一个有新增迁移的起点。
3. `--source-commit` 和 `--package-version` 必须来自审批后的本次构建。新版和旧版均需包含 Git 归档 `sources/bookorbit-source.tar` 及 `provenance/source-build.json`。核对 Git 归档提交、源码摘要、迁移文件、控制器和初始化脚本，拒绝没有来源证明的改写。
4. `--pg-image` 使用带 vector、uuid-ossp、pg_trgm 和 unaccent 的 PostgreSQL 18 镜像，须包含官方入口脚本、psql、timeout 及 postgres 账号。`--runner-image` 使用能执行套件原生二进制的 Linux amd64 Python 3.12 镜像。ARM 宿主须支持 amd64 模拟。容器以非 root 用户运行，应用运行用户需要只读访问这两份解出的目录。

```sh
python3 -B deploy/bookorbit/verify_schema_upgrade.py \
  --stage "$CANDIDATE_PAYLOAD" \
  --previous-root "$RELEASED_PAYLOAD" \
  --source-commit "$APPROVED_SOURCE_COMMIT" \
  --package-version "$CANDIDATE_VERSION" \
  --pg-image "$PG18_IMAGE_ID" --runner-image "$AMD64_PYTHON_IMAGE_ID" \
  --output "$REVIEW_DIR/schema-upgrade.json"
```

每个起点使用独立的临时 PostgreSQL 18 数据目录和应用状态目录，网络仅有回环接口，不接受外部数据库地址或生产凭证。旧应用先执行迁移，完成健康检查、初始设置、登录和 TXT 上传。检查文件全文及 Range 读取。跨库时在最后一条迁移账本插入处注入一次故障，由数据库序列确认触发，核对失败后账本与旧版完全相符。移除故障，执行目标迁移两次，每次都核对摘要、时间戳和记录总数。再启动新版，核对健康、登录、旧内容保留、新书上传和读取。

全部检查通过且输入未变化后，才在载荷目录外新建报告。调用方将报告写入 `schema-upgrade-acceptance.json`，把报告原始字节的 SHA-256 记入 `acceptance-build.json` 中的 `schemaUpgradeAcceptanceSha256`。输入发生变化需重新验收。该测试覆盖隔离库和应用进程，实际 DSM 安装钩子、生产备份及数据恢复仍需单独验收。

运行 `python3 -B -m unittest discover -s deploy/bookorbit -v` 检查离线拒绝条件和容器清理。这些测试不会生成可发布的验收报告。

## 平台接入

[验收配置](../../server/src/main/resources/upgrade-contracts.json)由平台随服务和 Worker 一起分发。当前启用的是 `bookorbit-native` 的 x86_64、PostgreSQL 18 验收。其他项目沿用已有验收要求，若要验证不同的数据库和业务接口，需要增加相应的验收器并补充基线测试。[其他四个项目的风险评估](../../docs/upgrade-risk-review.md)记录了现有覆盖范围。

新建 Worker 时预先准备以下两份按摘要固定的镜像，并用 `docker image inspect` 核对镜像 ID。构建脚本不能替换它们。验收期间容器只读挂载两个应用目录和探测脚本，PostgreSQL 使用临时内存文件系统。

```sh
docker pull pgvector/pgvector@sha256:63e9cea029fb69c2afb405eadc3e39e40d0619028d7745d203c04fd3352d3f2d
docker pull --platform linux/amd64 python@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64
python3 -B sspks_upgrade_contract.py --check-runtime
```

Worker 从本机平台库只读查询已发布版本，并按入库大小和 SHA-256 校验基线安装包。本机 Java 执行器提供平台数据库与安装包路径。独立 Worker 使用 `SPK_UPGRADE_DATA_ROOT` 下的 `platform.db` 和 `artifacts/`，也可用 `SPK_UPGRADE_DATABASE` 和 `SPK_UPGRADE_ARTIFACTS` 分别指定可信只读副本。默认与依赖归档目录同级。基线不可读时中断组包，不能把缺库当成空库。发布前服务端使用自己的当前记录复核。

1. [组装阶段](../../worker/sspks_upgrade_contract.py)在应用目录的临时副本上更新最终清单，对照 Git 归档核对迁移文件和升级脚本。源码里的报告不能代替本次验收。对每份旧包确认迁移历史。同一迁移指纹优先使用版本最高的实包。
2. 存在跨结构升级时，对所有起点运行上面的隔离验收，包括结构与目标相同的已发布版本。报告按起点记录实际迁移数量、版本、提交、文件摘要、中断重试结果和目标数量。只有跨结构路径需要注入迁移中断。
3. 写入报告后，Worker 在独立的断网只读容器里逐一运行候选版本自带的 `schema-upgrade-policy.py --root /target --previous-root /previous`。确认两端指纹和数量一致、脚本接受报告、没有执行数据库操作。即使只剩同结构基线，也须运行离线检查。此前缺少该接口的旧脚本不能用于新出包。
4. 审批、发布和新分配已审核制品到渠道时，服务端独立核对构建来源、实际 SPK、清单、报告和可升级版本集合。已有发布记录不追溯变更。上线后要恢复调度或清理，仍需单独确认设备升级、数据可用性和排障材料留存。

## 隔离回归记录

`3.13.0-10101` 至 `10103` 为同一组 157 条迁移，`10107` 为 161 条。使用真实 `10103` 与 `10107` 的临时副本验证了迁移中断回滚、重试、重复执行、健康检查、旧样本读取及新样本上传。服务端拒绝原版 `10107`。仅在隔离目录生成报告，未回写已发布文件。

另用 `10107` 应用文件和 `synology-v3.13.0-r10108` 提交 `15af57cd5fdcba563a699505e71359740956fb68` 的源码归档、升级脚本建立禁用发布的临时测试目录。两组起点均通过 PostgreSQL 18 与随包脚本离线检查。该测试未重新编译应用，未生成可发布的 `10108`，未在 DSM 上执行安装。

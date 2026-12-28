# 测试 NAS 的安装、升级与验收

[手册首页](../README.md) · [验收与设备](README.md)

**只在专用、可重置的隔离测试机上启用。** 设备管理的只读同步和 Agent 不需要本页权限。生产 NAS、共享开发 NAS 和能访问生产数据的环境都应保持只读。执行端只接受标记为 TEST 且已启用的设备。可用已核对指纹的 SSH，或改用[测试 Agent](device-agent.md#仅对隔离测试机开启主动验收)。每台设备每次验收都需管理员独立授权。

能调用本页执行器的系统账号有安装任意 SPK 的能力。包脚本、系统资源声明、依赖启动都可能改变整机状态。按整机管理权限保护这个账号及其密钥。不要把 SSH 密钥交给 Worker、项目脚本或其他用户。管理员须独立核实 SPK 来源和批准的摘要。仅安装固定的执行器不能阻止持有账号的人绕过平台自己发起请求。

## 部署准备

1. 为测试机准备可恢复的系统和测试数据快照。首装要先确认目标包从未安装或已按测试计划清场。平台不卸载旧包、不重置数据，也不会把同名套件视为同一个包。
2. 依照[设备接入](device-connection.md)登记专用 SSH 账号。选择测试环境，核实主机公钥指纹并完成只读同步，记下这台设备在平台的 ID。设备组中的每台设备都要单独配置。
3. 在 NAS 本机查验 `/usr/bin/python3`、`/usr/syno/bin/synopkg`、`systemctl`、`sudo`、`/proc` 和标准 DSM 套件目录可用。要求 Python 3.8 或更高版本、Linux 挂载点编号、systemd 服务控制组和标准套件账号。执行目录与所有上级目录应由系统管理员控制，普通用户不得写入。缺少这些能力时保留人工验收。
4. 从与平台同一修订取得 [execute.py](../../server/src/main/resources/acceptance/execute.py)。也可从 Spring Boot JAR 的 `BOOT-INF/classes/acceptance/execute.py` 提取。保留 LF 换行，核对文件 SHA-256 后，在隔离 NAS 的受控管理员终端安装。以下命令仅用于首次部署，`device-id` 改为平台设备 ID，已有设备不要重复初始化。

```sh
install -o root -g root -m 0755 execute.py /usr/local/sbin/sspks-acceptance
install -d -o root -g root -m 0700 /var/lib/sspks-acceptance
printf '%s\n' 'device-id' > /var/lib/sspks-acceptance/device-id
chmod 0600 /var/lib/sspks-acceptance/device-id
```

状态目录需要支持目录锁和同步写入。每次接收最多 16 GiB，暂存卷须比文件大小多出 128 MiB，另需为安装和备份预留足够数据卷空间。可在该路径挂载独立的私有卷。执行器拒绝把目录本身设为符号链接。请勿占满 DSM 系统分区。

5. 只为该专用 SSH 账号配置这一个无参数命令的非交互授权。用 `visudo` 校验配置，并以管理员核查最终生效规则。示例中的 `sspks_test` 换成测试账号。

```sudoers
sspks_test ALL=(root) NOPASSWD: /usr/local/sbin/sspks-acceptance ""
```

不需要授权通用 Python 解释器、shell 或任意 `synopkg` 命令。执行器在 SSH 无终端通道内调用 `sudo -n -- /usr/local/sbin/sspks-acceptance`。不会向 sudo 发送密码。SSH 指纹检查后还会比对执行器与平台内置脚本的 SHA-256，脚本版本不符时停止。此比对用于发现修订差异，不能证明远端系统可信。更新平台时须同步更新验收脚本。

## 实际检查和边界

- 同一设备验收任务沿用一个 UUID。服务端检查 SPK、套件 ID、候选版本和 SHA-256。NAS 在首装时要求目标目录不存在，在升级时要求 INFO 与基准精确一致、候选为更高的数字版本。上传前、安装前、每次停启及清理前都要重新取得授权。候选通过已验证的 SSH 流或主动连接的测试 Agent HTTPS 响应传输，NAS 复核实收摘要与包内 INFO，拒绝 `install_replace_packages` 跨包替换。
- NAS 调用 `synopkg install <本地临时 SPK>`，再核对已安装 INFO。服务未启动时调用 `synopkg start <套件 ID>`。选择重启后依次执行 `stop`、确认原进程退出、`start`、确认进程重新就绪。DSM 安装限制和依赖启动行为参阅[群晖 DSM 7 变更说明](https://help.synology.com/developer-guide/breaking_changes.html)和[生命周期脚本](https://help.synology.com/developer-guide/synology_package/scripts.html)。DSM 版本、交互向导及信任设置可能导致命令拒绝执行，不绕过这些限制。
- 进程检查要求 `pkgctl-<套件 ID>.service` 活动，并在其控制组中发现独立套件账号的非僵尸进程。升级还需确认旧进程退出，按进程号和启动时间区分复用的进程号。可选 HTTP 检查只访问设备的 `127.0.0.1`，端口必须由该服务进程持有，GET 需返回 2xx，不跟随跳转。容器代理、共享进程、定制账号、无常驻进程或不可核实的状态不能按此规则自动通过。已安装版本来自 INFO，应用内部版本需另用组包策略的版本字段或人工确认。
- 数据路径选套件 `var` 下最多 16 个稳定的普通样本文件，升级必填。单项最多 240 字符，分段只允许字母、数字、下划线、点及连字符。禁用绝对路径、空段、单独的点或双点、顶层 `.sspks-` 前缀、软链接、硬链接和子挂载。以套件账号读取，每个文件最多 64 MiB。首装核实可读，升级前后核对完整内容 SHA-256。请选不会随启动变化的配置、固定测试样本或预先准备的只读数据库样本。可变的在线数据库不适合做全文件相等校验。未执行 SQL 行级验证或外部数据库恢复测试。
- 菜单检查按[群晖 INFO 规范](https://help.synology.com/developer-guide/synology_package/INFO_optional_fields.html)核对标准单目录 `dsmuidir` 在 `/usr/syno/synoman/webman/3rdparty/<套件 ID>` 的注册链接及配置中的 `dsmappname`。桌面渲染和各用户实际可见性留给人工复核。

## 清理、断线和恢复

启用“检查受管升级备份和清理结果”时，升级候选须由支持本协议的新版 Worker 构建，且组包策略已配置受管副本和成功后清理。支持清理的新版包即使未选此检查，也会在实机验收中延迟清理。无法识别版本的旧受管脚本会阻止升级，请先通过流水线重建。未配置受管副本的包不能依赖此机制恢复。

执行器在升级前以套件账号独占创建 `var/.sspks-acceptance`，绑定包名、版本和任务 UUID。服务启动检查通过后暂时保留副本。所有已配置检查通过并再次获准后，执行器复核已安装助手的摘要，以套件账号调用清理入口。入口再次核对就绪状态、任务和本次副本凭据。未参加验收的正常升级沿用原有启动检查和清理策略，不依赖定时任务。

- 失败或取消会阻止后续许可。已开始的安装、停启或清理可能继续，取消不会逆转已经发生的改变。未获清理许可时不清理升级副本。清理中断可能只完成一部分，需逐项核实。
- NAS 在首次安装动作前写入仅 root 可访问的 `/var/lib/sspks-acceptance/<任务 UUID>.json`，含任务绑定摘要、样本摘要、旧进程标识和必要的助手摘要。重复任务拒绝再次安装。正常退出会移除本次暂存 SPK。异常终止后若有残留，先确认没有执行中的任务及安装进程再由管理员核实。保留任务收据以防重复执行。
- 断线后复核只读取收据、版本、服务和适用的检查结果，不执行上传、安装、启停或清理。缺失收据、脚本不一致、超时或权限不足均不自动放行。平台仅接收固定检查码与结论，原始系统日志、样本内容和 SSH 凭证不进入验收结果。
- 出现失败时检查 NAS 套件中心、相关服务日志、`.sspks-acceptance`、`.sspks-upgrade-pending` 和 `.sspks-snapshots`。在核实数据或还原测试环境前不要清除标记。默认只能将受管快照解压到隔离目录。若候选修订另行启用了[首次启动失败时自动恢复](lifecycle.md#升级后首次启动失败时自动恢复)，套件在首次启动失败且已确认停机时会尝试切换数据目录。请在授权前核对该策略。执行器检测到待复核标记后会阻止继续启动、清理或验收通过。执行器不会降级或卸载套件。修复后创建新任务并重新授权。

## 隔离验证

运行 `mvn -f server/pom.xml -Dtest=NasAcceptanceExecutorTest test` 和 `(cd worker && python3 -m unittest tests.test_nas_execution tests.test_upgrade)`。测试使用内存 SSH 通道、暂存目录、模拟进程和 HTTP，实际执行生成的升级钩子。尚未在真实 DSM 上执行安装、重启和清理。上线前先选择可恢复的测试 NAS 分别演练成功、失败和中断路径。

## 本地恢复演练的范围

`worker/tests/test_nas_execution.py` 使用临时 SQLite 数据库，在模拟升级中修改一行样本，确认验收和只读复核均阻断。生成的恢复助手将升级前的副本解包到私有暂存目录，测试核对数据库完整性和原记录，同时确认运行目录中的新值不受影响。升级副本和待处理标志都保留。[启动恢复测试](../../worker/tests/test_start_recovery.py)还覆盖启用自动恢复后交换 SQLite 数据目录、保留失败现场、并发变更拦截和停机复核。外部数据库恢复和真实 DSM 上的安装、切换、重启仍待验证。

## 数据库与菜单

[数据库策略](database-lifecycle.md)随组包修订写入验收脚本。设备先核对实际安装脚本与候选文件的摘要，再用套件账号调用只读检查。首装检查表和样本，升级时要求存在本次备份并对比保留记录。检查失败时停止后续清理。旧脚本不报告数据库结果。

流水线中的菜单检查证明链接和应用注册正确。按[菜单可见性检查](menu-verification.md)另外采集具体 DSM 用户的可见结果。离线依赖安装、旧包和多目录回退见[测试计划](test-plan.md)。

# SPK 平台运行与部署

JDK 21、Maven，Spring Boot 3.5.16；Vue 3 + Vite。旧站地址由新版 Nginx 兼容路由接管。

## 本地运行

在 server 目录设置 `SPK_ADMIN_SETUP_TOKEN` 为随机 64 位十六进制令牌，再执行 `mvn spring-boot:run`，端口 8090。通过管理工作台注册首个账号。
在 web 目录执行 `npm ci` 和 `npm run dev`，使用 Vite 显示的地址查看公开套件目录，点击「管理工作台」进入 `/#admin`。

首期数据库使用 SQLite，默认文件为 `server/data/platform.db`，可通过 `DATABASE_URL` 指定其他 SQLite 文件。应用启动时执行 `server/src/main/resources/db/schema.sql`，按当前表结构初始化空库。测试环境从旧版切换时使用新的 SQLite 文件。PostgreSQL 和 MySQL 归入后续的「适配多数据源」需求。

表用途和字段含义以中文保存在 SQLite 的 `spk_schema_comments` 表中。表说明的 `column_name` 为空字符串。支持 SQL 查询的数据库工具均可读取。下方查询显示安装包表的说明。

```sql
SELECT column_name, description
FROM spk_schema_comments
WHERE table_name = 'spk_artifacts'
ORDER BY column_name;
```

SQLite 默认启用 WAL，连接池上限为 4，可用 `SPK_DB_POOL_SIZE` 调整。读查询可与写事务并发，多个写事务仍排队，锁等待上限为 5 秒。数据库需放在运行平台的本地文件系统。使用 `jdbc:sqlite::memory:` 的独立内存库时，请将连接池上限设为 1。

管理台提供注册、登录与登出、账号审计、套件管理、第三方源预览和导入、上游版本检测、构建任务及 AI 服务配置。网页套件目录支持搜索、DS920+ 兼容性筛选和已发布版本下载。各项能力与验收状态见 [功能与实施清单](feature-checklist.md)。

管理员可在工作台上传第三方套件源的 DSM 目录 JSON，预览后选择有 MD5 的条目并上传对应的本地 SPK。后端校验 MD5、目录声明的文件大小（如有）、SPK 包名和版本。新套件导入为草稿，后续在安装包管理中发布。

管理台也可按 DS920+ 和指定 DSM 构建号读取远程目录。部署时用 `SPK_EXTERNAL_CATALOG_HOSTS` 配置逗号分隔的可信主机，默认留空。远程读取使用 HTTPS，拒绝重定向。只写主机名允许 443 端口，其他端口要单独列出，例如 `catalog.example.org:8880`。读取的目录可配合本地 SPK 导入。管理员确认具备再分发权限后，也可以选择由服务器下载 SPK。服务器下载主机由 `SPK_EXTERNAL_PACKAGE_HOSTS` 单独配置，沿用上述端口规则且拒绝重定向。如需通过代理访问第三方目录和 SPK，可在平台环境中设置 `SPK_EXTERNAL_HTTPS_PROXY=http://proxy.example.com:3128`。连接仍校验目标主机和 HTTPS 证书。文件大小上限为 1 GiB，校验通过后保存为草稿。

私有目录支持 Bearer Token。部署环境设置 `SPK_EXTERNAL_SOURCE_MASTER_KEY` 为独立的 64 位小写十六进制密钥，然后在管理台保存套件源和令牌。更新配置时留空保留令牌，修改 URL 时需重新填写，也可勾选清除令牌。服务端向绑定的 HTTPS 目录发送令牌。导入时可勾选让服务端为同源 SPK 下载使用该令牌。服务端重新读取已保存目录，核对所选套件、版本和 MD5，再请求目录声明的下载地址。文件主机仍须列入 `SPK_EXTERNAL_PACKAGE_HOSTS`，下载不跟随重定向。

## 群晖实时聚合第三方套件源

在「套件发布 → 第三方套件源」保存公开的 HTTPS 目录地址和请求设备的准确 DSM 版本（含构建号）。在该源的「实时聚合」中勾选「加入群晖套件源」，确认目录和下载地址可公开后保存。新源和历史源默认都未加入。修改地址、DSM 版本或凭证后要重新启用。DSM 升级后也要核对构建号。

- 群晖请求现有 `/repository` 接口时，平台并行查询匹配的源，将机型、芯片、固件和语言传给公开源，按机型隔离并发请求及备用目录。工作台「预览聚合」可填写完整机型标识，默认使用 DS920+ 和简体中文，列出各源选中的条目和错误。实时聚合不创建定时任务。已有的定时发现或自动导入规则仍独立运行，可在「构建与上游 → 调度任务」中管理。
- 群晖直接访问第三方的原始下载链接。平台不下载、不保存或重新发布第三方 SPK，也不代替 NAS 验证文件。只接入可信公开源。带 Bearer 令牌或私有密钥的源请保留原有访问方式。直连下载要求 HTTPS 同主机同端口，其他下载主机和端口须明确加入 `SPK_EXTERNAL_PACKAGE_HOSTS`。跳转页、网页、缺少有效大小或校验字段的条目、带有已识别私密参数的下载链接都不能直接使用。
- 平台按套件 ID 去重，忽略大小写。平台有记录、受保护或已暂停自动发布的套件由平台管理。第三方源之间先比较优先级（1 至 999，越小越优先），相同优先级选择数字版本更高者。单源排除列表优先于允许列表。选中后整条保留上游字段，工作台来源名只用于管理和预览。
- 所有来源共用等待时间，默认 3500 毫秒。可设 `platform.feed-timeout-ms`，范围 100 至 10000 毫秒。每个源可关闭故障回退。启用时，临时故障可使用同一配置、同一语言下 24 小时内的上次成功目录。备用数据只在内存中保留，最多 16 份，重启清空。认证拒绝或主机未获准时直接跳过该源。
- 移除 DSM 原有来源前，先用预览核对常用套件和版本，再从 NAS 验证实际目录、安装和更新。预览仅核对目录声明，没有验证 NAS 到下载站的网络和权限。

### 测试自定义目录

在「第三方套件源 → 实时聚合 → 请求与解析规则」设置公开参数，先选「测试当前规则」。测试使用已登记的 HTTPS 地址，单独请求这个源，不改启用状态或备用目录。结果显示输入字段、有效套件示例和未通过校验的原因。确认允许名单、优先级和发布范围时再用「预览聚合」。

- 标准 DSM 沿用原始展示字段。默认 GET。自定义请求还可使用 POST 表单，公开变量包括 `{language}`、`{unique}`、`{arch}`、`{firmware}`、`{major}`、`{minor}`、`{build}`。请求超时为 250 到 3500 毫秒，网络错误最多重试一次，聚合总等待时间仍有效。
- JSON 支持用 JSON Pointer 选取列表和列。列表可填 `/data/items`，根数组留空。将 `package` 指向 `/id`，将 `link` 指向 `/download/url`，其他字段同理。
- HTML 支持静态标签、类、ID 和后代选择器。可用 `article.package` 选择一个套件，`@data-id` 读取行属性，`a@href` 取相对或绝对链接，`.version` 取版本。平台不执行页面脚本，也不追踪重定向。
- 映射至少提供套件 ID、数字版本、大小（字节）、直连链接与 MD5（`md5` 或 `checksum`）。如原始目录有架构、测试版本、开发者、发布者等字段，请一并映射。只有标准 DSM 模式原样透传全部字段。停服告示、默认站点页或缺少校验信息的目录无法靠映射补齐。

## 组包时注册 DSM 主菜单

为 Web 服务填写管理端口、协议和相对入口路径。保存新组包修订后，未声明专用入口的套件会生成 `sspks-ui/config` 和多尺寸图标，默认只向管理员显示。已有 URL 入口沿用原来的应用标识及可见范围。Worker 会补全缺失的地址，确保菜单目录、图标和配置可以被 DSM 读取。未声明管理端口的后台服务不会自动生成图标。

新菜单随平台构建的 SPK 安装或升级后生效。已发布的包和第三方直连包不变。入口不可见时先检查套件运行状态、账户权限、INFO 的 `dsmuidir` 与 `dsmappname`、菜单配置和目录的可读性。

## 在 DSM 升级后自动清理备份

在「流水线编排 → 生成正式 SPK → 启停与升级」设置清理开关，审批打包修订，保存并运行流水线。新建或修改任意平台组包修订时，可以勾选「自定义备份路径和启动检查」。未启用自定义规则的旧配方沿用下表中的内置行为。设置随下一次构建进入 SPK，已安装的旧包不会自行变化。

每个路径相对于套件自身的数据目录（`SYNOPKG_PKGVAR`），可指定文件、目录，或用末级 `*.db` 匹配文件。每项都必须存在且不允许符号链接。任一规则没有匹配项、备份失败或磁盘空间不足时中止升级。自定义规则将数据归档到私有的 `.sspks-snapshots` 目录，只清理本套件在该目录下生成的快照。它取代内置清理规则，保留套件原有的升级脚本以及原脚本自行创建的副本。

快照为停服后的文件副本，不会导出外部数据库。数据库有日志、WAL 等关联文件时应选择完整的数据目录，并确认服务退出后不再写入。升级脚本使用 DSM 的 `/usr/bin/python3`。默认检查套件脚本的 `status` 返回码，另填 HTTP 端口时还会在本机请求指定路径，只有收到 2xx 才清理。勾选清理后，下次成功升级会一并清理该规则管理的旧快照。

DSM 先用新包的 `preupgrade` 运行升级检查及备份。原 `postupgrade` 成功后写入本套件、当前版本专用的待检查标记。新版本的 `start` 成功并通过服务检查后随即清理。未启动、启动失败或版本不符都会保留备份，下次启动可以再检查。没有定时清理任务。停用开关只影响备份清理。

| 套件 ID | 升级备份范围 |
| --- | --- |
| EmbyServerSSPKS | config、data 和 plugins，启动后检查本地 API 版本。升级前检查 8096 端口。与官方 EmbyServer 分开维护。 |
| qBittorrent | qBittorrent_conf 下的配置和任务数据 |
| bookorbit-native | backups 下按时间命名的 service.json 配置副本，不包含外部 PostgreSQL 业务表 |
| MoviePilot | before-upgrade 下的配置、内置数据库和插件快照，不清理正在使用的 config 或用户备份 |
| siyuan-native | preupgrade.tar 中的 workspace、home 和 access-code |

清理不包括平台保留的历史 SPK、外部数据库备份、独立迁移副本和其他套件文件。成品 SPK 发布流程不改写原包。升级副本无法替代独立的数据库和用户数据备份。

## 已安装的 MacBook 服务升级

在源码根目录用 JDK 21 执行 `mvn -f server/pom.xml package`，在 `web` 目录执行 `npm ci` 和 `npm run build`。回到根目录执行 `bash deploy/stage-macos.sh NEW_DIRECTORY`，提供一个尚不存在的目录。交付目录包含同批次的服务、前端、Worker、升级脚本和 SHA256SUMS。通过受信任的通道核对清单摘要。工作区有未提交改动时，revision 仅标识基线。

将完整目录传到目标 Mac 的同一文件系统，默认安装可用原安装账号双击解压目录内的 `Upgrade.command`。它会核对文件并调用同一升级脚本。需要先单独预检时，在交付目录内执行 `CHECK_ONLY=1 bash upgrade-macos.sh .`。确认预检通过后执行 `bash upgrade-macos.sh .`。脚本使用现有的 LaunchDaemon、虚拟环境及配置，仅对服务启停使用 sudo。默认安装位置为 `~/Library/Application Support/SSPKS Platform`，默认回环端口 18090。非默认实例使用 `SSPKS_HOME` 和 `SSPKS_PORT`。首次安装和已安装实例升级要分开处理。

切换前和停服期间复查活动任务。脚本移动旧版 runtime 与 web 并保留路径，启动后核对健康状态、首页和主脚本。检查失败会尝试恢复同批旧程序。数据库、配置、制品留在原目录。成功后在系统设置核对 Worker 心跳和能力，在运行监控核对队列与告警。恢复到较早程序前，核对旧版本是否识别当前发布保护和数据库结构。

### 在群晖排查保存第三方套件源时无响应

在目标 DSM 上测试配置的根地址。浏览器能打开目录只能说明浏览器所在设备的连接可用。以下示例面向 DS920+，`SOURCE_URL` 使用套件中心中填写的地址。命令保留系统的证书验证。

```sh
curl -sS --connect-timeout 5 --max-time 15 \
    --data 'unique=synology_geminilake_920%2B&arch=geminilake&major=7&minor=4&build=90080&package_update_channel=stable' \
    -w '\nHTTP %{http_code}  TLS %{ssl_verify_result}  connect %{time_connect}  total %{time_total}\n' \
    "${SOURCE_URL:?请指定套件源地址}"
```

- 连接超时时，核对 NAS 的出站路由和目标端口。使用 Tailscale 的 DSM 7 应用默认不能主动连接其他节点，参阅 [Tailscale 的群晖出站设置](https://tailscale.com/docs/integrations/synology#enable-outbound-connections)。
- 遇到证书校验错误时，检查证书链和地址是否匹配。采用 [Tailscale HTTPS 证书](https://tailscale.com/docs/how-to/set-up-https-certificates)时使用证书覆盖的完整域名，目录内下载与缩略图链接也应使用该域名。
- HTTP 200 时确认响应是含 `packages` 的 JSON，检查其中的图标和下载路径。返回 HTML 时检查根路径 POST 分流，返回空列表时检查机型及已发布版本。

### MacBook 的可选只读套件源

`deploy/macos-dsm-source.conf` 供单独的 macOS Apache 进程使用，平台升级时不会自动启用。它只转发套件目录和已发布的 SPK、图标，重写下载链接并限制客户端 IP。使用明文 HTTP，限回环测试或经所有者同意的可信局域网。不得配置公网端口转发。管理台继续使用独立的 HTTPS 地址。

在 MacBook 上从仓库根目录进行回环测试，先将 `PLATFORM_ORIGIN` 指向当前套件目录中下载链接的源地址，去掉末尾的斜杠。按 Ctrl+C 结束测试。

```sh
export SOURCE_ROOT="$(mktemp -d)"
mkdir "$SOURCE_ROOT/empty"
export SOURCE_ADDRESS=127.0.0.1 SOURCE_CLIENT=127.0.0.1 SOURCE_PORT=18996
export PLATFORM_PORT=18090
export PLATFORM_ORIGIN="${PLATFORM_ORIGIN:?请填写当前下载链接的协议与主机地址}"
/usr/sbin/httpd -t -f "$PWD/deploy/macos-dsm-source.conf" && \
    /usr/sbin/httpd -DFOREGROUND -f "$PWD/deploy/macos-dsm-source.conf"
```

如明确选用局域网模式，将 `SOURCE_ADDRESS` 固定为 MacBook 的局域网 IPv4，将 `SOURCE_CLIENT` 固定为 NAS 的单个局域网 IPv4，并确保两个地址都有固定租约。使用 `http://<MacBook 局域网 IPv4>:<SOURCE_PORT>/`。复核非指定客户端被拒绝、目录返回的域名和端口正确、管理路径不可访问、整包摘要和断点续传通过。访问记录在 `SOURCE_ROOT/source-access.log`，仅含时间、客户端、方法、状态、字节数和请求耗时。

## 系统设置

进入「系统管理 → 系统设置 → 自动化与构建环境」。修改前查看修订号，保存时系统检查版本。遇到其他管理员已保存的提示时，重新载入后再改。回退会写入新修订，镜像令牌独立管理。

- **依赖源与下载时限**　先登记 HTTPS 镜像并测试连接，再添加来源规则，将 npm 或 Python 锁文件的原站映射到目标，启用并保存策略。目标需要提供相同路径和内容。连接测试只检查站点响应，下载时仍逐个核对摘要。使用部署白名单或代理的实例按部署授权选择目标。令牌仅交给相应目标，建议设置独立的 `SPK_DEPENDENCY_MASTER_KEY`，未单独指定时沿用 Git 凭证主密钥。替换或清空令牌后，旧策略不会恢复原凭据。
- **构建环境**　预设保存执行器、固定镜像和依赖摘要。选用时复制到配方，更新环境后需重新选择并保存新修订。旧配方和进行中的任务保留原输入。
- **队列与重试、运行监控告警**　排队默认上限 180 分钟，符合条件的调度补试默认最多 2 次。已执行发布、通知等写操作时不自动重放。监控页显示连续失败、延误、缓存空间及投递异常，外部通知通过流水线或通知连接配置。
- **静态校验与供源预览、署名与发布保护**　静态固件与审批节点的实机证据要求分开。修改默认值后核对已有节点，已明确填写的值继续有效。页面可追加受保护套件，部署锁定的清单保持生效。

- **定时检查与发现**　上游检查和目录发现可分别设置包含秒的六段 cron 表达式。留空继承，填 `-` 停用。保存后核对时区、下次执行和检查记录。单条流水线的入口调度独立配置。
- **连接、通知与重试**　可调整 SMTP 连接与读写时限、Webhook 和 MCP 请求时限、目录和包下载时限、投递次数及退避。可停用授权的工作流 HTTP 目标。历史通知沿用入队时的次数上限，重投时核对原投递记录。
- **AI 计费与每日预算**　按提供方、模型及币种设置每百万输入和输出令牌价格，按 UTC 自然日统计。普通流水线不依赖模型服务。

部署端用 `SPK_APPROVED_PROXIES` 登记可选择的代理，格式为 `office=http://proxy.example:3128`，多项用逗号分隔。地址禁止携带凭据、路径或查询参数。依赖和第三方目录分别选择代理名称。页面登记的公共镜像要求直连。镜像令牌留空会保留，清除时需勾选清空。状态巡检周期由 `SPK_WARNING_POLL_MS` 控制，默认 60000 毫秒。需要外部告警时订阅 `OPERATIONS` 平台事件，核对首次告警和恢复事件。

配置分布和迁移计划见[平台配置排查](spk-workflow/configuration-audit.md)。仓库的 Compose 模板只传递显式映射的环境变量。自定义依赖源、工作流 HTTP 连接和发布保护清单等需按部署方式确认实际注入，不能仅凭宿主机的 `.env` 判断生效。

管理台「系统设置」显示生效的公开源前缀、安装包目录和上传上限。部署可通过 `SPK_PUBLIC_BASE_URL`、`SPK_STORAGE`、`SPK_MAX_UPLOAD_FILE_SIZE` 和 `SPK_MAX_UPLOAD_REQUEST_SIZE` 配置，修改后重启服务。单文件和单次请求上限默认均为 1 GiB。调整为大文件上传时，单次请求上限还需容纳 multipart 请求开销。

在「系统设置」可预览并归档超期且无引用的草稿。归档保留原安装包和操作记录。需要再次发布时，先在「套件管理」恢复为草稿。恢复期可在「执行额度与保留期限」设置，留空沿用 `SPK_ARCHIVE_RECOVERY_DAYS`，默认 30 天。期满后，管理员可以手动清理原 SPK 和派生索引。清理会再次核对引用，保留套件记录及操作历史，失败后可以重试。

## DSM 7 套件源预览

设置 `SPK_PUBLIC_BASE_URL` 为 NAS 可以访问的平台地址，例如 `https://spk.example`。使用统一 HTTPS 入口时，DSM 套件源填写站点根地址。后端 DSM 接口路径为 `/repository`。接口按请求的机型标识和芯片代号筛选，对稳定和 Beta 查询均提供稳定版套件，按 SPK 的 `os_min_ver`、`os_max_ver` 与机型范围筛选，每个套件返回最高兼容版本。缺少有效最低 DSM 声明的安装包仍可通过网页下载。

首次查询时，为已发布的 SPK 读取 INFO、计算 MD5 并验证 SHA-256。索引作为可重建的 JSON 文件保存在 SPK 旁边，后续请求直接复用。目录可返回本地化名称、简介和图标链接。DS920+ 已用生命周期验收包验证安装、升级、启动、停止及升级后数据保留。各托管模板与 Compose 的实机结果见交付清单。

### DSM 同类套件推荐

在「安装包 → 查看版本 → 版本详情 → DSM 套件分类」勾选一个或多个标准分类，保存后刷新 DSM 套件中心。同一套件 ID 的所有架构和版本共用这项设置，新版本自动沿用。全部取消并保存即可清除。网页自定义分类单独管理。

平台在正式源和验收源的本地条目中返回例如 `"category":["multimedia","productivity"]`，未设置时省略此字段。修改无需重打 SPK 或重新安装。第三方实时聚合条目沿用上游元数据。DSM 根据当前可见的套件、类别和设备状态决定推荐内容与顺序，分类不能指定或保证推荐位。

### 版本管理

在「套件记录」核对兼容声明并审核草稿，通过后才能发布。下架后可直接重新发布，撤回后须重新审核。所有状态变更在同一数据库事务中记录管理账号、前后状态和时间。重复提交同一状态不增加审计记录。管理员可在安装包列表点击「套件记录」查看发布历史、下载请求数和第三方来源。

在安装包列表或发布审批打开版本列表，可删除从未发布的草稿或已审核版本。删除会移除 SPK、元数据缓存、该版本的验收配置和关联记录。构建历史将相应任务显示为「产物已删除」。已发布版本通过下架或撤回退出供源。

流水线运行记录可以删除已结束的运行及其暂存 SPK。构建任务记录可以清理已结束且没有关联安装包、未被流水线或其他任务使用的构建、日志和脚本输出。删除上游项目会清理其调度、流水线、运行记录及其暂存文件。已生成的安装包可在版本列表单独管理。

在安装包版本详情的「DS920+ 验收源」选择「生成验收地址」，可将当前兼容版本提供给群晖套件中心。地址有效期为 24 小时，持有地址即可下载对应安装包，地址仅在生成时显示。在历史版本列表切到升级候选，选择「用原地址供给此版本」，刷新套件中心即可查看更新。验收结束后可撤销地址。版本的公开状态和正式套件目录继续独立管理。

### 管理端常用接口

管理接口需要管理员会话。先读取 `GET /api/public/csrf` 并保存会话相关 Cookie，向 `POST /api/login` 提交表单字段 `username` 和 `password`。登录及后续写操作按 `GET /api/public/csrf` 返回的 `headerName` 和 `token` 设置验证请求头。

| 功能 | 方法和路径 | 参数或返回值 |
| --- | --- | --- |
| 安装包列表 | `GET /api/admin/packages` | 套件、版本、来源、维护者、描述和入库时间 |
| 构建配方目录 | `GET /api/admin/builds/recipes` | 标识、版本、来源修订、发布者及时间 |
| 发布配方版本 | `POST /api/admin/builds/recipes` | JSON 字段 `recipeKey`、`projectId`、`revisionId`，来源修订须已审批 |
| 读取配方步骤 | `GET /api/admin/builds/recipes/{key}/{version}` | 读取指定版本的构建步骤与 SPK 打包来源 |
| 发布历史 | `GET /api/admin/packages/{id}/publication-history` | 指定安装包的操作记录 |
| 当前供源 | `GET /api/admin/repository/ds920-plus/{packageId}/offered-version` | 当前兼容版本和自动发布暂停状态 |
| 回退供源 | `POST /api/admin/repository/ds920-plus/{packageId}/rollback` | 表单字段 `artifactId` 为目标历史安装包，`expectedVersion` 为刚查询到的供源版本 |
| 恢复自动发布 | `POST /api/admin/repository/ds920-plus/{packageId}/resume-auto-publication` | 恢复后续定时任务使用的既有发布规则 |
| 上游调度状态 | `GET /api/admin/upstream/projects/schedule-status` | 启用状态、Cron 和时区 |
| 项目检测周期 | `GET /api/admin/upstream/projects/{id}/schedule` | 分钟值和下次可检测时间，时间为 Unix 毫秒 |
| 修改项目周期 | `PUT /api/admin/upstream/projects/{id}/schedule` | 表单字段 `intervalMinutes`，填 0 跟随平台 |

回退成功会暂停该套件的自动发布。如果当前供源版本在确认期间发生了变化，接口返回 HTTP 409。重新查询供源版本后可再次提交。回退影响套件源后续提供的版本，NAS 已安装的版本仍需独立处理。

## Docker Compose 部署

在仓库根目录创建权限为 0600 的 `.env`，设置 `SPK_ADMIN_SETUP_TOKEN` 和 `SPK_PUBLIC_BASE_URL`。运行 `docker compose up -d --build`，用 `docker compose ps` 检查状态。容器内置前端和 API，默认仅绑定宿主机的 `127.0.0.1:8090`。对 NAS 提供服务时，使用 [Nginx HTTPS 站点示例](../deploy/nginx-platform-https.conf) 将公开站点转发到该端口，套件源填写公开站点根地址。

Compose 默认项目名沿用原 `platform`，数据卷名称为 `platform_platform-data`。已有实例若通过 `-p` 或 `COMPOSE_PROJECT_NAME` 指定了项目名，升级时沿用原值。已有 `.env` 配置放在仓库根目录，或使用 `--env-file` 指向原配置。容器镜像从仓库根目录取前后端源码，构建定义位于 [deploy/Dockerfile](../deploy/Dockerfile)。

SQLite 数据库、SPK 与 DSM 索引存放在 `platform-data` 数据卷。冷备份时先停止平台容器，再备份该卷。升级前保留当前镜像和数据卷备份。恢复时先解包到独立空卷，使用原镜像启动，再核对账号、发布记录、DSM 目录和下载文件摘要，最后切换。

## Java 21 与 systemd 部署

如果构建机无法拉取容器基础镜像，可在本地分别运行 Maven `package` 和前端 `npm run build`，将 Spring Boot JAR 和前端 `dist` 放到服务器的 `/opt/sspks-platform/platform.jar` 与 `/opt/sspks-platform/web/`。创建专用系统账号 `sspks-platform`，安装 `deploy/sspks-platform.service`，在权限为 0600 的 `/etc/sspks-platform.env` 配置首次注册令牌和公开地址，再启用 systemd 服务。

使用 [Nginx HTTPS 站点示例](../deploy/nginx-platform-https.conf)，将示例站点名称和证书路径换成部署环境的实际值。在云安全组放行 TCP 443，平台服务监听本机 8090。工作台位于 HTTPS 站点的 `/#admin`，`SPK_PUBLIC_BASE_URL` 填该站点的 HTTPS 根地址。证书需配置自动续期和续期后重载 Nginx。

浏览器和群晖共用 HTTPS 站点根地址。浏览器直接访问时显示套件目录。 同一套件的公开版本按 SPK 数字版本从新到旧展示，补录历史安装包时仍然优先显示新版。带 DSM 查询参数的请求、DSM 的表单请求和请求 JSON 的客户端会得到 DSM 套件数据。原 `/repository` 也可继续访问。

`deploy/nginx-public-source.conf` 可继续在原站点提供 `/spk-platform/repository` 和 `/spk-platform/downloads/`，用于兼容已配置的群晖。确认 HTTPS 目录和下载从公网可达后，再切换 `SPK_PUBLIC_BASE_URL`，这样旧源返回的下载地址才不会指向尚不可达的新入口。运行数据位于 `/var/lib/sspks-platform/data`。

公网套件源可用 Python 3.9 或更新版本验证。运行 `python3 deploy/verify-dsm-source.py <套件源地址> <套件标识> <预期版本> --dsm-minor 4 --dsm-build 90080`，按实际 DSM 修改次版本与构建号。验证先核对 GET 与表单 POST 返回同一套件版本、下载地址、大小和 MD5，再检查完整下载、HEAD 和下载响应的 ETag 一致性，以及匹配 ETag 时的 HTTP 206 响应。续传使用过期 ETag 时，服务返回 HTTP 200 和完整文件供客户端重新下载。传入 `--expected-sha256` 可将完整下载与已批准的 SPK 摘要进行核对。如套件中心启用了 Beta 渠道，传入 `--channel beta` 复现其查询。实机版本核对后，可设置 `SPK_TARGET_DSM`，例如 `7.4-90080`，供健康接口显示。此值描述部署目标，目录兼容性仍按 DSM 请求参数计算。

从套件中心完成操作后，在同一条验收命令追加 `--access-log /var/log/nginx/access.log --since 2026-12-06T09:00:00+08:00`，时间换成该次实机测试的开始时间。首次安装使用 `mode=install`，在线升级再追加 `--from-version <升级前的SPK版本>`。可重复填写 `--access-log` 以包含轮转日志。脚本核对已验证安装包的下载路径、DS920+ 客户端、DSM 构建号、操作类型和完整传输字节。套件中心的安装状态、启动与升级后数据保留继续在 DS920+ 上确认。

使用临时验收源时，在操作前对候选版运行供源校验，加上 `--expected-sha256 <安装包摘要> --save-reference <本次验收的JSON文件>`。校验通过后，脚本保存安装包路径、大小和目标参数。撤下临时源后，沿用相同的地址、套件、版本、DSM 参数及摘要，把 `--save-reference` 改为 `--reference`，再附上本次日志和操作开始时间，即可离线复核。在线升级同时传入 `--from-version`。未确认完整下载时，结果会区分没有匹配的 DSM 请求、只发送了 HEAD、分段响应、访问被拒绝或传输字节不足等情况。

部署平台内验收源时，保留 HTTPS 配置中的验收路由和专用日志格式。该格式保留实际传输的字节数、安装包标识及 DSM 安装或升级参数，并从访问日志及验证器保存的下载路径中省略地址凭据。

### SQLite 配置示例

首次部署可按下列格式填写 `/etc/sspks-platform.env`。将示例域名替换成 NAS 可访问的正式源地址，将注册令牌占位符替换成 `openssl rand -hex 32` 的输出。已有实例使用原环境配置和 SQLite 数据库。

```ini
SPK_PUBLIC_BASE_URL=https://spk.example
SPK_TARGET_DSM=7.4-90080
DATABASE_URL=jdbc:sqlite:/var/lib/sspks-platform/data/platform.db
SPK_STORAGE=/var/lib/sspks-platform/data/artifacts
SPK_ADMIN_SETUP_TOKEN=<随机注册令牌>
```

首次启动前创建数据目录并交给 `sspks-platform` 系统账号。空库使用注册令牌从浏览器创建首个管理员，也可改用不少于 12 字符的 `ADMIN_PASSWORD` 在启动时创建。已有管理员时服务继续使用 SQLite 内保存的账号。

### 已有 systemd 实例升级

在构建机安装 JDK 21、Maven、Node.js、npm 和 `shasum` 后，运行 `bash deploy/package-systemd.sh /path/to/output-directory`。脚本从当前 Git 提交提取源码，运行后端测试并构建前端，生成带提交号和 SHA-256 清单的部署包，其中还包含 systemd 单元、升级脚本、正式源和验收源的 Nginx 配置、旧站导入工具及套件源校验脚本。请先提交要发布的变更。

使用可信发布包，包内应包含 `platform.jar`、`web.tar.gz`、`revision` 和 `SHA256SUMS`。升级前备份 SQLite 数据和套件文件，再在服务器上以管理员权限执行 `bash deploy/upgrade-systemd.sh /path/to/release.tar.gz`。脚本校验产物，等待 Worker 空闲，替换应用文件，并验证健康接口、新前端入口及浏览器实际下载的入口脚本 SHA-256。新版发布包同时包含 `build-worker.py`、`build-spk.sh`、`build-application.sh` 和 `package-spk.py`，升级时一起安装。Nginx 配置由部署者在对应站点引入。启动失败时恢复上一版 JAR、前端和 Worker 脚本。数据库和套件文件由升级前的数据备份单独恢复。 健康接口和前端校验通过后，脚本更新 `/opt/sspks-platform/revision`。若升级前 Worker 定时器正在运行，脚本会恢复定时器，确认启动成功后才结束升级。恢复定时器失败会回退应用文件和版本标识，再尝试启动原定时器。首次使用该版本升级脚本的旧实例可能尚无此文件。

正式切换前暂停写入并等待 Worker 空闲，然后备份 SQLite、对应的套件目录、当前版本文件与部署环境配置。SQLite 可用在线备份 API 取得一致副本，归档后校验摘要。需要恢复数据时，先将同一备份解包到独立目录，用旧版 JAR 在回环端口启动。核对 SQLite 完整性、非清理状态套件的文件大小和摘要、发布历史及 DS920+ 下载。恢复到正式目录前停止平台与 Worker，并保留当前目录以便核对切换期间产生的记录。

### 升级已有 Worker 的日志配置

应用升级脚本会替换 Worker 程序。已有实例的 systemd 单元由部署者维护。若现有单元未将标准输出和标准错误写入 journal，可运行 `sudo systemctl edit sspks-build-worker.service`，设置以下覆盖项：

```ini
[Service]
StandardOutput=journal
StandardError=journal
```

运行 `sudo systemctl daemon-reload`，并用 `systemctl show sspks-build-worker.service -p StandardOutput -p StandardError` 核对两个值都为 `journal`。配置在定时器下一次启动 Worker 时生效。

### 按任务查询构建输出

管理员可在「构建任务记录 → 阶段时间线」按尝试查看输出预览，或下载 gzip 日志。每个任务最多保留最近十份回传日志。预览接口为 `GET /api/admin/builds/{id}/logs`，归档下载为 `GET /api/admin/builds/{id}/logs/{attempt}/download`，均需管理员登录。

平台启动后每五分钟按构建尝试的 UTC 结束时间清理过期日志预览和归档，每批最多 32 份。默认保留 30 天，可通过 `SPK_BUILD_LOG_RETENTION_DAYS` 配置 1 至 3650 天，重启服务生效。构建状态、时间线、镜像记录、套件文件和审核记录仍可查询。缺少结束时间的历史日志继续按每任务十份的上限保留。systemd journal 的保留期由服务器配置管理。

管理台的「构建任务记录 → 阶段时间线」可查看固定提交、镜像、配方和每次尝试的阶段耗时。systemd Worker 每次运行最多领取一个任务，将阶段标记和继承的子进程输出写入服务器日志。按任务 ID 找到对应的 systemd 调用 ID，再读取该次运行的输出。任务重试时可能有多个调用 ID。

打开排队、运行或取消中的任务时，时间线会刷新任务状态。执行端每次心跳上报当前阶段，自定义步骤显示审批修订中的名称。任务结束后，界面自动读取本次的阶段历史和日志。旧版执行端只上报任务状态。

```bash
task_id='<构建任务 ID>'
sudo journalctl -u sspks-build-worker.service -o json --no-pager |
    jq -r --arg marker "Build ${task_id} stage=claimed" \
        'select(.MESSAGE == $marker) | ._SYSTEMD_INVOCATION_ID // empty' |
    sort -u

sudo journalctl -u sspks-build-worker.service \
    _SYSTEMD_INVOCATION_ID='<选定的调用 ID>' --no-pager
```

带凭证的 Git 操作会抑制子进程错误输出，避免写入凭证。构建输出的保留期由服务器 journald 配置决定。

Worker 在领任务之前会清理上次异常退出遗留的构建容器和临时目录。清理按同一安装目录、运行账号和状态目录确定范围。同一范围只允许一个 Worker 进程持有工作锁。被中断的任务仍按平台租约超时，管理员可在任务历史中重试。 清理后，Worker 会检查工作目录所在文件系统的可用空间，默认至少 2 GiB，可用 `SPK_WORKER_MIN_FREE_BYTES` 调整。低于阈值时任务继续排队。「构建任务记录」与「系统设置 → 构建镜像缓存」显示当前执行方式的最近一次预检、工作区可用空间和阈值。预检失败会显示原因，恢复后原排队任务继续领取。HTTP Worker 每次可以尝试领取任务前报告预检。Java 调度在队列有任务时报告。报告超过 90 秒会显示为上次预检，长时间构建时也可能出现。平台重启后由执行端重新回报。

在 Linux 的 HTTP Worker 环境（例如 `/etc/sspks-worker.env`）或 Java 本地构建的平台环境中，可设置 `SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES`。例如 `536870912` 表示领取构建前至少留有 512 MiB 宿主可用内存，默认 `0` 表示关闭这项检查。工作台显示宿主机 `MemAvailable` 和配置阈值。低于阈值或无法读取时，任务继续排队，资源恢复后的预检通过时可领取原任务。

使用独立 HTTP Worker 时，长时间源码构建需要在平台服务与 Worker 环境中同时设置 `SPK_BUILD_TIMEOUT_SECONDS`。默认 `900` 秒，允许 `60` 至 `3600` 秒。平台的构建租约预留额外 300 秒处理拉取、归档和上报。若使用 systemd HTTP Worker，同时将 `TimeoutStartSec` 调整为至少构建时限加 300 秒。

**执行预算**　Java 本机模式也传递构建时限、BuildKit 客户端内存与快照驱动，外层超时按任务预算加 300 秒计算。独立 Worker 需同时满足平台注册能力和本机资源限制。仓库的 systemd 示例保留 66 分钟，升级旧服务时核对已安装单元。已领取的尝试保留当时的额度与 Git 策略。详见[配置排查](spk-workflow/configuration-audit.md)。

### 平台事件 Webhook

默认关闭。设置 `SPK_WEBHOOK_URL` 为受信 HTTPS 接收地址，并用 `SPK_WEBHOOK_CATEGORIES` 指定逗号分隔的 `UPSTREAM`、`EXTERNAL` 或 `PACKAGE`。可在部署环境中设置 `SPK_WEBHOOK_TOKEN` 作为 Bearer 令牌。启用后，新事件以 JSON POST 投递，字段为事件 ID、分类、对象 ID、结果、业务错误码及毫秒时间戳。请求携带 `Idempotency-Key`，接收方可据此去重。临时错误最多尝试三次，投递状态保存在 SQLite。

在部署环境配置逗号分隔的 `SPK_WEBHOOK_ALLOWED_HOSTS` 后，管理员可在「平台事件 → Webhook 投递状态」配置最多 10 个独立通道。设置 `SPK_WEBHOOK_MASTER_KEY` 为独立的 64 位小写十六进制密钥可加密保存通道令牌。变更接收 URL 会清除旧令牌并隔离旧投递。停用通道会暂停后续投递，保存配置不会发送测试消息。

### 第三方套件源定时发现

部署时设置 `SPK_EXTERNAL_SOURCE_SYNC_CRON` 启用轮询，例如 `0 * * * * *` 每分钟轮询一次。管理台在套件源的「定时发现」中设置独立间隔，填 0 停用。发现使用已保存的 DSM 目标矩阵，并在套件源页面报告目录变化、变体减少、认证错误和限流。失败会保留上次成功结果作为下一次比较基准。默认只发现目录变化，也可以从合并预览手动导入。对有权再分发的套件，可按套件标识和目标架构配置「自动下载待审」。规则仅选择最新的数字版本，保存为草稿，后续由管理员审核和发布。同版本出现不同校验信息时暂停该规则的下载并报告异常。变更套件源 URL 后需要重新确认规则。

对于明确启用自动发布的 DS920+ 同步规则，配置必须通过验证的 DSM 构建号，并将该目标加入已保存矩阵。候选包先保存为草稿。管理员下载安装到测试 NAS 后，在版本详情填写结果。后续同步仅在同源目录仍提供同一变体、对应 SHA-256 在指定构建号的最新记录为通过时自动发布。撤回和下架的版本须由管理员决定是否恢复。

### 上游定时检测

默认关闭。设置 `SPK_UPSTREAM_CHECK_CRON` 为 Spring 六段 cron 表达式即可启用，例如 `0 0 */6 * * *` 每 6 小时检查一次。通过 `SPK_UPSTREAM_CHECK_ZONE` 指定时区，默认为 UTC。检测按顺序处理已保存项目，沿用手动检测的成功记录。项目可设置 1 至 10080 分钟的独立间隔，填 0 跟随平台。自定义间隔到期后，在下一次平台定时轮询时执行。手动检测仍可随时触发。GitHub 限流时，客户端对同一身份暂停请求，其他到期项目继续检查。定时流水线的版本查询按[上游补查策略](spk-workflow/configuration.md#github-版本查询与限流)恢复。默认只记录候选与变化。保存项目后可在「上游处理策略」启用构建待审，选择已审批流水线和 SPK 基础版本及下一个修订号。下次定时检测会将当前固定提交入队，按项目、流水线修订和提交去重。修改仓库、来源、引用或关联 Git 凭证会暂停自动构建与发布，已开始的任务完成后交人工审核。重新启用后，同一仓库及凭证下已在运行或成功的相同提交、流水线修订和 SPK 基础版本继续复用。旧任务的来源记录保留，其自动发布资格需遵守原有暂停规则。源切换前撤销的排队任务可按新来源重新排队。

选择「通过 DS920+ 实机验证后发布」时，需确认再分发权限并指定 DSM 构建号。定时检测仍指向最新自动构建的固定提交时，平台核对产出该包的构建记录。该次构建须通过已配置的项目测试及 SPK 静态校验。该 SPK 摘要在指定构建号的最新实机记录也须通过。缺少构建记录的旧产物继续留在人工审核流程。启用自动发布时，下一 SPK 版本必须高于该套件已公开发布的任何数字版本，包括已下架版本。发布前也会复查历史。解除手动回退的暂停后，可按原审批门槛恢复先前发布的同一安装包。

上游项目可选「自动发现最高稳定 Tag」。可填写固定前缀，例如 `synology-`。前缀后识别 `v1.2.3`、`1.2.3` 和带数字修订号的 `v1.2.3-r4`，按数字比较并解析为固定提交。预览最多读取 10 页，每页 100 条，达到扫描上限时提示改用指定 Tag。

### 导入旧站 SQLite 套件索引

在部署机用 Python 3.9 或更高版本在解压的部署包目录中运行 `python3 import-legacy.py /var/www/spk`，先检查旧索引引用的文件、大小、MD5 和 SPK 元数据。先对旧站的一致备份执行检查，再用同一备份追加 `--apply` 并输入新平台管理员密码。导入会重新检查所有文件，全部通过后才登录并上传。默认访问本机 8090，可用 `--port` 指定实际端口。

导入走平台的上传、校验和去重流程，新记录保存为草稿。同一文件重复导入会返回已有记录。逐项核对结果后，可在管理端选择发布。

旧 PHP 站迁移验收通过后，可在原监听地址的 Nginx server 块使用 `deploy/nginx-legacy-source.conf`。原根路径及 `/index.php` 的 DSM 查询转至新版目录，浏览器仍通过根路径打开公开目录。部署前在独立监听端口核对原地址格式、完整下载和分段下载，再切换正式监听配置。回退时恢复已备份的旧 server 块。

### 按固定提交运行本地构建

独立工作区项目可添加「资源来源 → 本地应用归档」，将归档输出连到「生成 SPK」，后接「校验套件」。点击「运行流水线」上传已在本地构建的 `.tar.gz`，填写本次 SPK 版本和可选的 SHA-256。档案和版本固定在运行记录中，重试按相同输入执行。

应用归档可以直接以应用文件为根目录。需要额外 DSM 文件时，归档可包含 `sspks-application.json`（字段为 `schemaVersion: 1`、`packageId`、`version`）、`payload/`、可选的 `dsm/scripts/`、`dsm/conf/`、`dsm/WIZARD_UIFILES/` 和两种套件图标。打包时校验包 ID 和版本与平台配置匹配，使用已审批打包配置生成 INFO，从归档读取的 DSM 脚本在 Worker 上仅校验及归档，由 DSM 在安装或运行时执行。请先在隔离环境核对安装、启动和升级。

### 在流水线中引用上游资源

在「上游资源 → 资源库」保存固定提交的 Git 源码归档、GitHub Release 的 SPK 附件、HTTPS 归档或 SPK、平台已有的归档或 SPK。Git 源码归档需要公网 GitHub 仓库和完整提交 SHA。Release 附件需要固定标签、附件名后缀和文件摘要。HTTPS 资源使用现有资源节点的下载限制与 SHA-256 校验。

在「流水线编排 → 资源来源」点击「从上游资源选择」，选择需要的资源后保存流水线。已保存的流程固定所选修订，运行时从快照读取其取件参数，节点详情显示资源名和修订号。资源编辑会创建新修订，需要升级绑定时，在节点里选择新修订并保存。资源归档会从选择器移除该资源，现有绑定仍然可以使用。

之前通过项目维护的分支、标签、凭证和检测入口在「上游资源 → Git 项目配置」编辑。新建 Git 源码资源时可从已有 Git 项目填充仓库地址，再指定要使用的固定提交。「本地应用归档」仍可在启动独立流水线时上传当次文件。

### 上游接入、定时检查与发布

在「上游资源 → Git 项目配置」选择接入方式并填写仓库地址，点击「接入并自动发布」。同一仓库已有项目时复用原项目。多个项目共用仓库时，在目标项目行点「自动接入」。定时检查属于流水线触发设置，可在「调度任务」核对下次检查时间。

| 接入方式 | 版本来源 | 工作台如何处理 |
| --- | --- | --- |
| 从源码构建 SPK | 最高稳定 Tag、正式 Release 或指定分支 | 按固定提交构建应用，再用平台组包配方生成 SPK。无需仓库发布二进制附件。 |
| 获取 Release 成品 SPK | 正式 Release | 核对附件、版本规则和套件 ID，按上游提供的摘要校验下载内容，保留原包。 |
| 自动识别 | 依次尝试正式 Release、稳定标签、main、master | 发现 SPK 时先选择附件或源码。新建项目匹配通用配方和环境后可直接启动。 |

旧版单节点流程仍会按原计划检查版本。确认自动接入后，平台在原项目上创建发布步骤，沿用检测时间、时区、标签前缀、附件规则和版本检测策略，并将本次候选入队。已编排的其他流水线不会被覆盖。

若需自行指定构建命令、依赖、打包脚本或 INFO，可在「流水线编排」打开旧检测项目，点击「补全源码构建流程」或「补全成品 SPK 流程」。补全只加载编辑草稿，保留原检测计划，默认人工审批。核对各节点后手动保存。未保存时原检测任务继续运行。

形如 `app-v1.2.3-r42` 的标签对应版本 `1.2.3-42`，源码打包启用自动递增时按此修订号起算。成品附件规则可填写文件名后缀，含 `{version}` 的规则按本次标签末尾的点分数字版本匹配完整文件名。确认分发权限后，转换时要求附件唯一且 SHA-256 有效。每次运行会校验下载内容和套件 ID。

### 兼容旧版检测任务

批量部署时可给 `deploy/stage-macos.sh` 传入第二个参数，指定一次性检测清单的 JSON 文件。清单是最多 50 项、64 KiB 以内的数组，元素字段与 `POST /api/admin/upstream/projects/monitor` 相同。默认部署不附带清单。程序启动后只读取 JAR 旁的 `initial-monitors.json`，用工作台的检测服务逐项创建任务，跳过已有仓库，处理成功后重命名为 `initial-monitors.applied.json`。如某项配置无效，检查已导入的项目并修正清单后重启。首次网络检测失败会保留日历任务，等待下次检查。清单不接受构建步骤、发布或清理策略。

### 版本下架和清理

下架会停止在套件源分发，SPK 仍占用磁盘。需要立即清理单个下架包时，在「安装包列表 → 查看版本」核对套件 ID、版本、架构和文件大小，点击「删除版本」。手动删除会一并移除该版本的 SPK、DSM 索引和相关下载记录。清理预览的文件大小合计只表示逻辑大小，磁盘实际可用空间还受快照、共享块和其他文件写入影响。

### 为群晖套件中心生成更新日志

在「流水线编排 → 生成 SPK」设置「更新日志生成方式」并保存流水线。新节点和未指定模式的旧节点默认选择「自动提取上游发行说明」。已明确选择手动的节点继续使用固定文案。手动和定时运行共用此设置，已发布套件的内容不变。

| 生成方式 | 本次打包时的行为 |
| --- | --- |
| 自动提取上游发行说明 | 使用本次标签对应的公开 GitHub Release 正文 |
| AI 中文摘要 | 根据本次正文生成中文摘要，AI 不可用时用原文 |
| AI 中文摘要 + 自定义说明 | 在自动生成的内容后追加配方中保存的长期说明 |
| 手动填写（固定内容） | 每次原样复用配方中的 `changelog`，空值时省略 |

自动模式下没有对应正文或请求失败时，使用本次上游名称和标签，分支使用本次提交。工作区、无公开仓库或使用 Git 凭证的项目只使用套件名称和实际打包版本。AI 只处理公开正文的前 12000 个字符，按项目设置的顺序选择可用服务，未指定顺序时按名称选择。预算不足、超时或响应不合格时使用原文。

只切换模式时保存流水线即可。修改固定文案或自定义说明须保存打包草稿、审批并绑定新修订。多架构循环使用各架构的配方。编辑器的 INFO 预览显示配方内容。运行时把自动生成的正文合并为单行、限制在 800 个字符内，再按模式追加长期说明。节点日志记录实际使用的来源。任务入队时固定 INFO，Worker 重试与制品校验沿用该快照。发布后套件源读取 SPK 中的 `changelog` 供 DSM 展示。

### 按套件定时清理已发布的历史安装包

在「安装包列表」找到目标套件，点击同一行「查看版本」旁的「清理策略」。弹窗显示套件名称和 ID。每个套件 ID 单独保存开关、保留数量、发布保护期、执行时间和上次结果。同名套件也按 ID 区分。

新套件默认关闭自动清理，默认保留最新版和 2 个历史版本。历史版本数可填 0 到 100，填 0 只保留最新版。发布保护期可填 0 到 3650 天，默认 0 天。执行时间默认每天北京时间 03:00。先点「预览清理范围」，核对当前套件的版本和预计删除的文件总大小，再勾选「启用每日清理」并保存。预览只读，保存后到指定时间才会执行。停用时取消勾选并保存。

从全局策略升级时，工作台把原设置一次性复制给当时已有的套件，停用旧的全局计划。旧计划的全库执行量留在原记录里。手动删除某套件的全部版本后，重新上传的同 ID 套件从默认设置开始。

按套件 ID、架构、DSM 版本范围、机型及正式版或测试版分别保留数字版本号最高的一版和 N 个历史版本。保护期从最近一次发布算起，处于保护期的版本即使超出数量也会保留。跳过无法识别的版本、未发布的包、暂停自动发布的套件、有活动引用或无法核验的文件。已领取清理的文件会进入清理中状态，失败时后续任务会重试。

公开版本清理失败后，手动和定时重试都会检查该套件的清理策略是否仍启用、是否有活动引用、是否受私有保护，并核对尚存的 SPK 文件摘要。若文件已被替换，平台停止清理该文件。通过接口保存策略时，启用开关须传 JSON 布尔值，历史版本数和保护天数须传整数。

清理会永久删除 SPK 和文件索引，同版本同架构无法重新上传。发布和下载记录保留，在「安装包列表」按「文件已清理」筛选。清理不影响群晖上已安装的应用、用户数据或工作台的构建配方。

「已下架」表示已停止对外提供，文件仍在磁盘上。这类版本不参加已发布版本的定时清理。需要永久移除时，在该行点「查看版本 → 删除版本」，核对套件 ID、版本、架构和大小后再确认。手动删除会移除该版本和对应文件，引用它的验收源和上游资源会失效。

### 外部 AI 接入工作台

管理员在「AI 配置 → MCP 接入令牌」选择一个项目、有效期和权限。新令牌默认只读，有效期默认 90 天，可设为 1 至 365 天。只在签发后显示一次明文，工作台保存摘要。撤销后，客户端的下一次请求即失效。更换令牌时先签发并更新客户端，再撤销旧令牌。

在支持自定义请求头的 MCP 客户端配置工作台所示 HTTPS 地址（路径 `/api/public/mcp`）、Streamable HTTP 和 `Authorization: Bearer <Token>`。该服务面向服务端客户端，支持版本 2026-07-28、2025-11-25、2025-06-18 和 2025-03-26。接口使用工作台签发的 Bearer 令牌。

- `get_project`、`list_runs`、`get_run`、`search_logs`、`get_artifact` 查询令牌所属项目。
- `start_workflow` 仅在勾选「允许触发流水线」后开放。调用方需提供 `requestId`，重试同一次操作时使用相同标识。可选的 `entryId` 指定项目已启用的手动入口。运行会按已保存的配置继续，包括自动审批和发布。
- 本地应用归档仍从平台的文件上传入口发起。上传创建运行后，可用上面的 MCP 工具跟踪运行及生成的 SPK。

Linux 构建节点可以用专用非 root Worker 账号运行 `worker/build-spk.sh CHECKOUT COMMIT_SHA IMAGE_DIGEST_OR_ID OUTPUT_SPK`。管理员预先准备可信的本地 Git checkout 和支持 linux/amd64 的构建镜像，并提供完整提交 SHA，以及镜像仓库摘要或离线导入后核对的完整镜像 ID。使用无根 Docker 时，容器 UID 0 映射到专用宿主 Worker 的非 root UID，容器仍禁用 capabilities 和提权。该提交内的 `.spk/build.sh` 接收一个输出路径参数，负责将 SPK 写入该路径。构建脚本可以用 `/tmp` 暂存中间文件。

Worker 将指定提交归档后只读挂载到容器。任务关闭网络，限制 CPU、内存和进程数，最长等待 15 分钟。依赖需预置于镜像或源码归档中。构建目录应位于有磁盘配额的独立节点，只执行已审核配方。产物须通过平台的上传校验和发布审核。该命令可由管理员手动运行，也由下文的自动 Worker 调用。

登录后可用 `GET /api/admin/builds` 查看最近 50 条构建任务。向同一路径提交 `projectId`、`commitSha` 和 `image` 可将项目最近检测到的固定提交加入队列。相同构建输入复用同一任务。当前 API 持久化任务为 `QUEUED`，后续由 Worker 领取执行。

Worker 用独立的 HTTP Basic 凭证访问本机后端。部署时为平台配置 `SPK_WORKER_PASSWORD`，值为随机生成的 64 位小写十六进制字符串。账号固定为 `spk-worker`，配置留空时该账号不可用。公开 Nginx 路由仅暴露套件源与下载，Worker API 经本机回环地址访问，默认端口为 8090。预览或验收实例使用其他本机端口时，在 Worker 环境设置 `SPK_WORKER_API_PORT`。

### 隔离 BuildKit 构建

需要调用 `docker buildx build` 的项目可以复用「隔离 BuildKit (Bash)」步骤。在流水线的「构建与测试」中编辑构建配方，选择该执行器，填写固定的客户端镜像、仓库构建入口命令及归档产物路径。客户端镜像应包含 Bash、Git、Docker CLI、Buildx 和项目脚本需要的解释器。保存并审批配方后，在节点中选中修订。资源来源选择 Git Tag，连接「生成 SPK」，首次验收从页面手动运行，按节点查看实际提交、构建日志及草稿结果。

启用此能力的专用 Linux amd64 Worker 需支持非特权用户命名空间。部署时用 `SPK_BUILDKIT_IMAGE` 指定已缓存在本机的官方 rootless BuildKit 镜像摘要或完整镜像 ID，镜像用户为 1000:1000。`SPK_BUILDKIT_MEMORY_GIB` 控制单个构建后台的内存上限，默认 2 GiB。脚本容器沿用 1 GiB 上限。每个步骤启动独立的 rootless BuildKit，使用该步骤网络命名空间内的回环端点和独立存储，任务清理时移除。后台的 seccomp 和 AppArmor 配置允许 rootless 嵌套构建，请在专用构建节点启用。脚本容器保持原有权限，并通过 Buildx remote 驱动连接后台。[BuildKit rootless 运行说明](https://github.com/moby/buildkit/blob/master/docs/rootless.md)

`SPK_BUILDKIT_SNAPSHOTTER` 默认 `native`。确认构建卷支持无根 OverlayFS 挂载和写入时，可配置 `overlayfs` 以减少构建层复制，也可设为 `auto` 由 BuildKit 选择。

`SPK_BUILDKIT_CLIENT_MEMORY_GIB` 设置 BuildKit 客户端容器内存上限，默认 1 GiB，可配置为 1 至 16 GiB。大型本地导出会消耗客户端内存。分配时为 BuildKit 后端、客户端及其他容器合计预留足够的 Worker 内存。

管理员可将 `SPK_BUILDKIT_CONFIG` 设置为 Worker 宿主机上只读的 buildkitd.toml 绝对路径，在其中配置 registry 镜像。配置文件须可供后台用户读取，并由部署管理员维护。使用镜像时，出口代理也须允许其认证和镜像层下载域名。

默认断网。需要联网的配方由部署方配置专用的 Docker 内部 IPv4 bridge（`--internal` 和 `com.docker.network.bridge.gateway_mode_ipv4=isolated`，旧版 Docker 可设置 `com.docker.network.bridge.inhibit_ipv4=true` 禁止向网桥分配宿主地址），仅连接受控出口代理及构建任务。`SPK_BUILDKIT_NETWORK` 指向该网络，`SPK_BUILDKIT_PROXY` 指向网络内的 HTTP 代理，例如 `http://egress:3128`。代理按项目依赖所需域名放行，并拒绝宿主、内网和元数据地址。配方不能更换出口网络。节点仅在本地镜像和网络检查通过后声明支持 v14，普通 Worker 继续领取已有任务。源码步骤需要真实 Git 提交，以便脚本校验 HEAD。脚本可通过 `SPK_SOURCE_REF` 和 `SPK_SOURCE_COMMIT` 读取本次任务锁定的引用和提交，仅有归档树时会给出错误提示。

### 注册远程 Worker

在平台服务配置 `SPK_WORKER_REGISTRATIONS`，格式为逗号分隔的 `节点名=凭证`。节点名以小写字母开头，最多 32 个字符，支持小写字母、数字及连字符。每个节点使用独立的 64 位小写十六进制随机凭证。`spk-worker` 保留给既有本机账号。添加、轮换或移除节点配置后，重启平台服务使配置生效。

在节点服务配置 `SPK_WORKER_NAME` 和 `SPK_WORKER_API_URL`，并通过既有 `worker-password` 文件交付该节点的凭证。API 地址填写证书可信的专用 HTTPS 站点根地址，例如 `https://workers.example.com`。通过受信网络访问该站点，由它将 `/api/worker/builds/` 转发给平台。公开套件源继续使用部署中原有的路由配置。

注册的节点从同一队列按执行能力领取任务。构建和镜像任务的租约绑定领取节点，续期、Git 凭证领取及结果回传均核对该绑定。停用一个节点后，已领取任务按租约期限回收。远程执行节点应能读取相应的已核验依赖归档，以及任务需要的离线镜像归档。

`POST /api/worker/builds/claim` 返回最早排队的任务。支持心跳的 Worker 使用 90 秒滚动租约。平台按构建时限加 300 秒计算硬截止时间，默认合计 20 分钟。无心跳的兼容模式直接使用硬截止时间。执行端或服务管理器可能更早终止进程。 `POST /api/worker/builds/{id}/finish` 接收 `leaseId`，成功时附带 `file`，失败时省略文件。成功产物经过标准 SPK 上传检查并关联到任务。下一次领取会把过期运行任务标为超时。管理员可在构建任务记录中取消排队或运行中的任务。排队任务立即取消；运行任务进入「正在取消」，此时服务端拒绝产物入库，执行端在下一次心跳发现租约失效后停止构建，清理本任务的构建容器，再用无文件的完成请求确认取消。待确认的任务仍占用构建槽位。执行端离线时，租约到期后显示「已取消」，即可重试。

### 构建镜像缓存

在平台部署环境设置 `SPK_BUILD_IMAGE_REGISTRIES`，以逗号分隔允许的镜像仓库主机名，可附端口。例如 `public.ecr.aws,quay.io`。管理员在「系统设置 → 构建镜像缓存」提交包含完整 SHA-256 摘要的镜像引用。已在排队或执行中的同一引用会沿用现有任务。

构建节点首先检查本地缓存。缺少镜像时，执行端使用当前 Docker 配置向仓库拉取指定摘要，核对镜像标识和 `linux/amd64` 平台后保存结果。私有仓库凭证由构建节点自身的 Docker 配置管理。托管流水线和仓库脚本构建使用本地镜像，应用构建容器在断网环境中执行。

使用多架构索引时，流水线保留配置的仓库摘要，镜像缓存和构建结果记录所选 `linux/amd64` 变体的配置 ID。各阶段日志同时包含配置引用、核验后的配置 ID 和平台。需要从本地索引解析变体的构建节点使用支持 `docker image inspect --platform` 的 Docker API 1.49 或更高版本。普通单平台镜像沿用兼容的本地检查。 [Docker 镜像检查说明](https://docs.docker.com/reference/cli/docker/image/inspect/)

后台显示排队、执行、结果和更新时间，下载、认证或平台校验失败可重新提交。执行端离线后需要等待租约到期。

管理员可在受信构建机用 `docker image inspect --format '{{.Id}}' 镜像引用` 获取完整镜像 ID，用 `docker image save --output image.tar 镜像引用` 导出一个未压缩的 Docker 归档。在「构建镜像缓存 → 导入离线镜像」上传归档并填写完整 ID。执行端核对 Linux amd64、配置摘要和各镜像层的内容摘要，只将校验通过的单镜像导入本地 Docker。归档中携带的标签会被移除。之后在流水线填写同一个完整镜像 ID。镜像 ID 是镜像配置的摘要，可用于离线复现。

在平台服务和执行构建的 Worker 或 Java 本地调度中配置同一个 `SPK_BUILD_IMAGE_ARCHIVES` 绝对路径。systemd 部署可用 `/var/lib/sspks-platform/image-archives`，归档目录由平台服务账号所有，组为 Worker 账号的组，权限为 `2750`。平台将文件保存为 `0640`，Worker 只读。默认每包最大 1 GiB，可用 `SPK_BUILD_IMAGE_ARCHIVE_BYTES` 配合反向代理的请求限制调整。当前归档用于重复准备镜像，部署者可在镜像稳定入库后按磁盘空间清理留存文件。接口为 `POST /api/admin/build-images/offline`，上传原始 `application/x-tar` 内容，并用 `X-Build-Image-Id` 请求头提供完整 ID。

### 构建依赖缓存

在「构建与上游 → 提交构建」选择项目和「平台流水线」，进入「项目流水线 → 新建修订」。每个修订保存一到十二个有序构建步骤，每步选择 Shell、Python 3 脚本、Maven、npm、pnpm、Python wheel 或 Compose，填写固定镜像、工作目录和归档产物路径。脚本步骤填写脚本内容，Python 3 脚本的镜像须包含 Bash 和 Python 3。

npm 和 pnpm 步骤可填写 `package.json` 中的构建脚本名，例如 `compile` 或 `build:release`。留空时运行 `build`。填写名称后使用 v9 修订，名称随流水线审批，安装依赖仍使用项目锁文件。API 将名称保存在对应步骤的 `command` 字段。

在「SPK 配置」可填写「打包产物中的图标」，路径相对于选中的 SPK 打包步骤所输出的目录，例如 `public/logo.png`。Worker 在组包前读取其中的 PNG 或 JPEG，生成 DSM 套件中心需要的 64 × 64 和 256 × 256 图标。使用产物图标的修订需要支持 v10 的 Worker，路径随修订审批。留空沿用项目配置的图标。

步骤可选择前序步骤的产物作为输入。产物以只读方式挂载到 `/stage-inputs/<步骤标识>`。仅选一个输入时，也可通过 `/stage-input` 或环境变量 `SPK_STAGE_INPUT` 读取。所有步骤按列表顺序在独立的断网容器内执行。「SPK 打包来源」指定提供部署物的步骤，平台使用该步骤的归档和修订中的 DSM 配置组装、校验并保存 SPK 草稿。可用单个 Shell 步骤生成部署目录并直接打包。

选「项目测试 (Bash)」可运行测试命令，例如检查前序构建的应用能否启动。测试步骤可以读取前序产物，归档路径留空。配置包含测试步骤时使用 v7，执行端须支持 v7。所有测试步骤通过后才组装 SPK。构建时间线逐次记录项目测试和 SPK 静态校验，未运行的检查显示「未执行」。DS920+ 实机结果在安装包版本详情中按 SPK 摘要记录。

在「流水线编排」打开项目，从画布工具栏进入「单次构建」，可填写独立的应用版本。留空时，Release 和 Tag 使用入队时固定的完整标签，分支显示固定提交及「应用版本未记录」。构建时间线和安装包详情分别显示应用版本、SPK 版本及可识别的数字修订号、源码提交和流水线修订。自动构建继续使用策略中的 SPK 基础版本和递增修订号。相同构建输入重复提交时复用已有任务，之前记录的应用版本保持固定。

Compose 步骤可直接读取仅引用现成镜像的仓库清单。含 build 的服务请使用[容器方案与缓存说明](spk-workflow/configuration.md#从-dockerfile-和-compose-生成套件)中的准备和归档步骤。也可先用脚本步骤生成清单并归档，随后在 Compose 步骤勾选对应的前序产物，将归档路径填为 `input:prepare/compose.yaml`。其中 `prepare` 是前序步骤标识，文件路径相对于它的归档根目录。只引用前序 Compose 产物的基础修订使用 v5。含 BuildKit 的修订使用 v14 或 v16。使用自动生成的镜像归档方案时，平台和 Worker 一起更新，确保包含 sspks_compose.py。

常规步骤配置使用 v4。旧版模板和前置阶段的修订可继续构建。通过「复制到新草稿」可将旧主模板转成普通构建步骤，并保留前后步骤的产物交接。保存修订后先审批，再提交构建任务。

开发者、开发者主页、发布人员和图标在「上游项目」中维护。修改后新建流水线修订，在审批前核对有效的 INFO 和图标来源。部署可通过 `SPK_PUBLISHER_NAME` 设定默认发布人员。原生前台进程可在流水线按启动命令生成启停脚本，并通过 `SPK_DATA_DIR` 传入持久化目录。平台保留最终产物的文件名或目录名。若最终产物为 `app` 目录，启停脚本应从套件安装目录调用 `./app/启动文件`。

应用启动后需要准备数据库或监听端口时，可在脚本生成器填写「就绪检查命令」，例如包内可执行的 `./bin/check-ready`。在套件安装目录运行，命令以状态码 0 表示就绪。等待默认 180 秒，可按应用调整。新进程超时会尝试正常停用，并将原因显示在 DSM。若未填写检查命令，启动后只确认进程运行。修改检查方式后保存并审批新的流水线修订。

可用 `GET /api/admin/builds/projects/{projectId}/pipelines` 查看修订，向同一路径提交 `stages`、`packageStep` 及套件配置创建新修订。每个步骤用 `stepKey` 标识，用 `inputSteps` 引用前序归档。通过 `POST /api/admin/builds/projects/{projectId}/pipelines/{id}/approve` 审批。入队时向 `POST /api/admin/builds` 提交 `projectId`、最近检测到的 `commitSha`、`pipelineRevisionId` 和要写入 SPK 的 `packageVersion`。

使用仓库自带的 `.spk/build.sh` 时，可填写「预期 SPK 版本」，与托管流水线共用同项目的排队版本占用。构建脚本自行产生版本，回传时读取包内 INFO 比对。尚无预期版本时可留空，入库仍校验包标识、版本和架构的内容冲突。

「构建任务记录」汇总 DS920+ 单目标在所选项目范围内的全部历史记录，再按状态筛选任务列表。列表每页显示 50 条，过期的运行租约归入超时。项目配置删除后仍可按历史项目查看任务。在对应安装包的版本详情打开「DS920+ 实机验证」，可按摘要记录已完成和待验证的步骤。选「部分完成」保存进度。「发布审批」列表显示每份安装包在部署目标 DSM 上、与当前 SHA-256 对应的最新实机结果，可打开版本详情查看记录。自动发布要求该摘要及 DSM 构建号的最新实机记录为「通过」。

在「安装包列表 → 版本详情 → SPK 套件中心声明」点击「校验并读取安装包」，工作台按记录的 SHA-256 校验当前文件，再读取包内的中文和默认简介、开发者与发布人员、从属套件和打开入口。包含 `conf/PKG_DEPS` 时，详情显示依赖文件及其中的 DSM 和套件版本条件。DSM 优先读取这份文件。容器运行声明同时检查 INFO、`conf/PKG_DEPS` 和 DSM Docker Project 资源。实际按钮、链接可达性和启停仍在 NAS 上验收。 [群晖 PKG_DEPS 规范](https://help.synology.com/developer-guide/synology_package/pkgdeps.html)

为已运行的旧套件补加 DSM 打开入口时，套件中心会在进入升级确认前检查 INFO 的 `adminport`。若旧进程仍在该端口监听，DSM 可能直接报告冲突。可以为新版选择空闲端口，同时调整应用监听端口、就绪检查和 INFO，随后在旧版继续运行时复核安装前检查。

平台模板使用 Maven、npm、pnpm 和 pip 的离线选项。依赖可随固定摘要的镜像预置，也可由 Worker 部署配置 `SPK_WORKER_DEPENDENCY_ROOT`，按「镜像引用的 64 位 SHA-256／模板名」保存缓存。例如 Maven 放本地仓库文件，npm 放 npm cache，pnpm 放 store，Python 放 wheel 文件。Worker 将匹配目录只读挂入构建容器。Maven、npm 和 pnpm 将其复制到本轮工作目录以供工具写入。缺少依赖时本次构建会失败，管理员可在可信环境补齐缓存后重试。

需要审批后仍能使用同一份依赖时，在可信环境把缓存目录中的内容打成 `.tar.gz`，计算归档的 SHA-256，并以 `archives/<SHA-256>.tar.gz` 发布到 `SPK_WORKER_DEPENDENCY_ROOT` 下。归档根目录使用模板原有的缓存目录布局。实际执行构建的 Worker 或 Java 本地调度账号需要有读取权限。

在对应的流水线步骤填写「依赖归档 SHA-256」并保存、审批修订。预览显示完整摘要，固定归档需 v8 或更新版本。在每次执行该步骤前，Worker 校验归档摘要，将解压内容只读挂载到 `/dependency-cache`，并在阶段日志记录实际摘要。归档缺失、损坏或摘要不符时，该步骤失败。更换依赖时，将新归档按新摘要入库并审批新修订。未填写摘要的步骤沿用原有的镜像及模板缓存。API 字段为 `stages[].dependencyArchiveSha256`。

在「系统管理 → 系统设置 → 构建依赖归档」可上传本地 `.tar.gz`，可选填预期 SHA-256。平台检查压缩完整性、归档路径和条目类型，以计算出的 SHA-256 保存。重复提交相同归档会返回已有记录。复制列表中的摘要后，在对应流水线步骤固定它。归档只包含普通文件和目录，例如从缓存根目录执行 `tar -czf dependencies.tar.gz -C cache .`。默认允许上传 512 MiB，解压数据校验上限为 4 GiB。

从 pnpm 10 的 store 创建依赖归档时，保留包索引与内容文件，排除 `v10/projects` 中指向取包工作目录的符号链接。Linux 上可执行 `tar --hard-dereference --exclude='./v10/projects' -czf dependencies.tar.gz -C /path/to/pnpm-store .`。在目标平台对应的构建环境预取依赖，以准备锁文件要求的可选平台依赖。

在 Java 服务与执行构建的 HTTP Worker（或同进程 Java 调度）的部署环境设置同一个 `SPK_BUILD_DEPENDENCY_ARCHIVES` 绝对路径。systemd 单机可使用 `/var/lib/sspks-platform/dependency-archives`。目录所有者为平台服务账号，组为 Worker 账号的组，权限设置为 `2750`。平台写入归档时使用 `0640`，Worker 通过组权限读取；中间目录需允许 Worker 遍历。已有 `SPK_WORKER_DEPENDENCY_ROOT/archives` 继续可读。容器部署将同一卷以可写方式挂给平台，以只读方式挂给 HTTP Worker。

管理 API 为 `GET /api/admin/build-dependencies` 和 `POST /api/admin/build-dependencies`。上传直接发送文件作为 `application/gzip` 请求体，带上 `Content-Length`，可用 `X-Dependency-SHA256` 声明预期摘要。上限可用 `SPK_BUILD_DEPENDENCY_UPLOAD_BYTES` 调整，同时确认反向代理允许该请求大小。上传流直接写入归档卷中的临时文件。

镜像有固定的 HTTPS 下载地址时，可提前将已锁定的归档拉进同一个缓存。平台服务配置 `SPK_BUILD_DEPENDENCY_MIRROR_ORIGINS`，填允许的 HTTPS 来源，多个来源以逗号分隔。来源包含主机和非默认端口，例如 `https://artifacts.example.com:8443`。配置后，在「构建依赖归档」使用「从 HTTPS 镜像预取」，填写直接下载的 URL 和预期 SHA-256。镜像应返回 HTTP 200、原始 tar.gz 字节和准确的 Content-Length。

认证镜像可通过平台服务环境配置 `SPK_BUILD_DEPENDENCY_MIRROR_TOKENS`，每项格式为 `https://artifacts.example.com=令牌`，多个条目以逗号分隔。令牌按 HTTPS 来源绑定。可用 `SPK_BUILD_DEPENDENCY_HTTPS_PROXY=http://proxy.example.com:3128` 为该类请求单独配置 HTTP CONNECT 代理。平台验证 HTTPS 证书、拒绝重定向，并按上传归档相同的容量及 SHA-256 规则保存。镜像地址、令牌和代理留在平台控制进程中，Worker 仅读取校验后的归档。接口为 `POST /api/admin/build-dependencies/fetch`，JSON 字段为 `url` 和 `sha256`。

在「上游项目」检测已保存的 GitHub Release 后，带 SHA-256 的非 SPK 附件提供「准备构建依赖」。平台重新核对 Release Tag、固定提交、文件名、大小和原始摘要，然后将原文件封装到现有离线归档。页面显示归档摘要，将其填入构建步骤的依赖归档字段并审批。步骤从 `/dependency-cache/<附件文件名>` 读取原文件，`/dependency-cache/.spk-release.json` 保存发行标签、提交、下载地址、大小和原始摘要。ZIP 等上游压缩包保留原始字节，由已审批的构建步骤决定如何读取。

### 通过工作台从锁文件准备离线依赖

节点、端口、连线属性和循环操作见[通用 SPK 流水线使用说明](spk-workflow/usage.md#新版画布操作)。

在画布中添加「环境依赖」，用多条记录配置 npm、Python 和其他归档。在 Git 项目中，将「资源来源」输出的 `repository` 和 `commit` 绑定到各依赖的仓库及提交输入。锁文件路径相对于该提交，也可绑定其他节点输出。在构建步骤声明「工作流归档输入」，审批后将对应依赖输出绑定到同名输入。

- npm 使用 `package-lock.json` v2/v3，按锁定 URL 和 SHA-256、SHA-384 或 SHA-512 摘要准备缓存。已有 npm 构建模板会从归档执行 `npm ci --offline`。使用自定义构建步骤时，将缓存复制到阶段可写目录，并将该目录传给 npm 的 `--cache` 参数。仓库内工作区链接继续由 npm 处理，远端 Git 依赖和无完整性摘要的包须用其他准备方式。
- Python 使用 `uv.lock` v1，选择标准 CPython ABI 与 Linux x86_64 或 aarch64。可以只收录 wheel，也可以在没有匹配 wheel 时收录带锁定 URL 和摘要的源码包。工作流产物根目录可作为 pip 的 `--no-index --find-links /dependency-cache` 来源。安装清单可由构建环境对同一提交执行 `uv export --frozen` 获得，依赖分组和标记仍按项目配置决定。源码包的编译工具和后端需在断网构建环境中提前提供。
- 「读取源码字段」支持 JSON Pointer、TOML 点分键和单行字面量赋值。按 MoviePilot 官方 CLI 的匹配方式，可将该节点指向 `version.py`，选择「键值赋值」并填写 `FRONTEND_VERSION`。把输出 `text` 绑定到「解析指定发行版」的 Tag，再取得对应的前端发行附件。此节点只读取 Git 文件，适用于其他项目的版本号和配置值。

依赖准备默认访问 npm 的公共包源和 PyPI 的文件存储，并可使用已授权的 HTTPS 镜像。下载校验失败时节点报错。归档内的 `.spk-dependencies.json` 保存锁文件 SHA-256、文件地址和校验值。Python 归档还列出当前目标未收录的包，便于区分不适用的依赖分支和待补齐的输入。

### 流水线调度

在「构建与上游 → 流水线编排」打开目标流水线，选中触发节点。默认入口和额外的定时入口可以分别设置时间。保存后生效。原有每小时、每天、每周和每月计划继续有效。见[可视化配置示例](spk-workflow/configuration.md#定时触发)。

默认入口选择「改用平台调度」并保存后，会清除该入口单独设置的时间或旧版检测间隔，跟随「系统管理 → 系统设置 → 自动化与构建环境 → 定时检查与发现 → 上游检查」。全局上游检查停用时，跟随它的入口不再自动检测。其他独立定时入口不受影响。

预览接口 `POST /api/admin/upstream/projects/schedule-preview` 返回接下来三个计划时刻的 Unix 毫秒时间戳。固定间隔使用 `frequency=INTERVAL` 和正整数 `intervalMinutes`，自定义计划使用 `frequency=CRON` 和 `cron`。两种方式都需要时区 `zone`。预览不会保存配置或触发构建。调度器延迟时跳过积压轮次，固定间隔沿原定时间向后计算。

### Java 本机构建

构建队列由独立的 Java 调度器轮询。

Linux 单机部署可设置 `SPK_LOCAL_BUILD_ENABLED=true`。Java 每 15 秒检查一次队列，空闲时最多执行一个任务，并在构建期间续租。执行器使用已审批的流水线和固定源码提交，沿用现有的 Docker 构建与 SPK 组包脚本。阶段、日志和产物由 Java 写回平台，成功产物入库为草稿。

systemd 发布包已将构建工具安装到默认目录 `/opt/sspks-platform`。从源码试跑时，可以把 `SPK_LOCAL_BUILD_TOOLS` 指向仓库的 `worker/` 绝对路径。默认从 `PATH` 查找 `python3`，也可用 `SPK_LOCAL_BUILD_PYTHON` 指定解释器。托管流水线需要 Python 支持 `tarfile.data_filter`。构建状态目录默认为 `./data/local-build`，可通过 `SPK_LOCAL_BUILD_STATE` 指定，目录需由平台运行账号独占。

启用前让平台运行账号访问自己的无根 Docker，并准备固定摘要的构建镜像。平台服务默认用 `ProtectHome=true` 隐藏 `/run/user`。如果 Docker 套接字在该目录下，可以用 `systemctl edit sspks-platform.service` 添加以下覆盖，把 `1234` 换成平台账号的实际 UID。[systemd ProtectHome 说明](https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html#ProtectHome=)

```ini
[Service]
ProtectHome=tmpfs
BindReadOnlyPaths=/run/user/1234
```

在 `/etc/sspks-platform.env` 配置 `DOCKER_HOST=unix:///run/user/1234/docker.sock`、`XDG_RUNTIME_DIR=/run/user/1234` 和该模式的开关。Git 代理、证书、镜像和缓存沿用现有构建变量。等待外部 Worker 结束当前任务后停用 `sspks-build-worker.timer`，再重启平台。使用 `journalctl -u sspks-platform.service` 查看执行器诊断。常规 Compose 部署可继续配合外部 Worker。

### 自动执行 Worker

托管模板的 Worker 需要支持 `tarfile.data_filter` 的 Python，例如 Debian 13 的 Python 3.13。执行器安装 Pillow 后可领取至 v9 流水线，支持项目图标、项目测试、固定依赖归档和 npm／pnpm 构建脚本名。Debian 可安装 `python3-pil`。缺少 Pillow 时，执行器只领取 v5 及以前的修订。Worker 先在断网容器产出应用归档，再在独立的组包阶段安全展开归档并使用已审批的 DSM 元数据组装 SPK。阶段时间线分别记录构建、组包和静态校验。原有仓库脚本仍可直接生成 SPK。

仓库脚本出包也受项目部署策略约束。「原生优先」和「仅原生」下，`INFO` 或 `conf/PKG_DEPS` 的 Docker 或 Container Manager 依赖及 DSM 的 `docker-project` 资源都会使校验失败。升级时一并更新 Java 服务和构建执行脚本。旧执行脚本仍可领任务，Java 服务会在入库时拒绝不符合策略的产物。

在「构建记录 → 阶段时间线」可以展开单个阶段的输出。状态和耗时按尝试保存，历史记录缺少结束时间时显示为空。HTTP 上传阶段的耗时当前无独立计时。每次尝试的输出预览最多 256 KiB，超出时各阶段保留输出尾部。下载归档收集执行端收到的构建输出，按阶段标识，单次保留上限为解压后 8 MiB；达到上限时归档写入明确的省略标记，完整命令输出仍可在服务器 journal 的保留期内查询。收到取消请求并正常停止的任务可下载中断前输出。Worker 进程被强制终止或无法回传时，可在服务器 journal 中查询已产生的日志。带凭证或通过代理的 Git 拉取仅记录阶段和失败摘要。

通过 systemd 发布包安装 Worker，或将 [worker/](../worker/) 的构建脚本和图标安装到 `/opt/sspks-platform/`。安装 `deploy/sspks-build-worker.service` 及同名 timer。使用专用 `sspks-worker` 系统账号运行。把与后端一致的 Worker 密码写入 root 专有的 `/etc/sspks-worker-password`（0600），再在 `/etc/sspks-worker.env` 配置 `DOCKER_HOST=unix:///run/user/<实际 UID>/docker.sock` 和 `XDG_RUNTIME_DIR=/run/user/<实际 UID>`。准备所需固定镜像后启用 timer。Worker 在领取前检查运行账号、构建脚本和 Docker 服务，Docker 不可用时任务继续排队。每次运行仅领取一个任务，直接从公开 GitHub 获取固定提交，将生成的 SPK 回传为草稿产物。

平台的 HTTPS Git 版本检测和 Worker 源码拉取均支持部署变量 `SPK_GIT_HTTPS_PROXY`，可在平台和 Worker 的环境文件中分别配置，例如 `http://proxy.example.com:3128`。代理配置仅传给 HTTPS Git 子进程，Worker 的本机 API、镜像构建和断网容器均继续使用原有路径。代理如需认证，把配置放在受保护的服务环境文件中。

腾讯云无法稳定连接 GitHub Git 服务时，可以在 Worker 环境中配置 `SPK_WORKER_MIRROR_DIRECTORY`。管理员将可信仓库的 bare 镜像保存为 `<仓库 URL 的 SHA-256>.git`，并向 Worker 提供只读权限。镜像包含任务固定提交时优先从本地获取，否则继续使用 GitHub HTTPS。上游版本检测仍使用项目配置的 GitHub API。

Worker 直接从公开仓库通过 HTTPS 拉取 Git 提交，默认最多尝试三次，共用十分钟。管理员可在「系统设置 → Git 源码拉取」调整 Git 总时限、低速等待、公开直连尝试次数、归档回退及其时限。设置在 Worker 下次领取任务时生效。按默认设置，传输速度连续 90 秒低于每秒一字节时，Git 会中止该次请求。需要真实 Git 提交的 BuildKit 步骤保留 Git 拉取错误；接受源码树的步骤在 GitHub 传输失败时可尝试官方源码归档。Worker 调用 GitHub API 获取固定提交的树摘要，核对归档重建的 Git 树，校验通过后才进入构建。源码归档最多准备七分钟，后续阶段使用本次构建任务的剩余时间。认证仓库和配置了 Git 代理或自定义证书的仓库继续使用相应 Git 配置。

需要把慢速下载放在构建入队前，可以在工作台加入「准备固定源码」。将上游项目的仓库和提交接到该节点，再把「源码归档」输出接到构建节点的「已准备源码（可选）」端口。平台保存归档及提交对应的 Git 树，支持该端口的 Worker 领取任务后离线核对并使用这份源码。重试构建节点时可以沿用本次运行中已准备的归档。

管理员可以向 `POST /api/admin/builds/{id}/retry` 提交重试。接口保留原仓库、提交和镜像，将失败或超时且无关联产物的任务重新排队。旧租约随重试失效。

构建来源详情显示升级后 Worker 回传的 `.spk/build.sh` SHA-256。仓库脚本出包后，Worker 在 `validate-spk` 阶段校验 INFO、应用载荷和 gzip 完整性，再读取配方摘要并上传。部署 Worker 时一起更新 `build-worker.py` 与 `build-spk.sh`。旧 Worker 仍可回传 SPK，历史任务没有配方摘要时只展示已有的来源字段。

### 流水线通知连接

在工作台的「通知配置」保存可复用的连接和默认收件人。可选通用 Webhook、SMTP 邮件、企业微信应用、企业微信群机器人、飞书自定义机器人、Synology Chat、Telegram、IYUU 和 WxPusher。节点内选择已有连接并编辑模板，使用「插入系统字段」来插入流水线名称、节点、执行摘要、状态或处理链接。

通用 Webhook 和 Synology Chat 使用 HTTPS。通用 Webhook、Synology Chat 和 SMTP 的自定义目的主机需要在部署变量 `SPK_WEBHOOK_ALLOWED_HOSTS` 中登记。SMTP 支持 587（STARTTLS）和 465（TLS），使用发件人邮箱登录。连接凭证使用 `SPK_WEBHOOK_MASTER_KEY` 加密保存。连接保存后可点「发送测试」，使用默认收件人或填写本次测试的收件人。测试和运行记录会显示渠道是否受理，以及允许列表、连接、TLS、认证等可识别的失败原因。第三方消息格式见各服务文档。 [飞书自定义机器人](https://open.feishu.cn/document/client-docs/bot-v3/add-custom-bot) · [Synology Chat](https://kb.synology.com/en-au/DSM/help/Chat/chat_integration?version=6) · [Telegram Bot API](https://core.telegram.org/bots/api#sendmessage) · [IYUU](https://iyuu.cn/article/3)

在「流水线编排 → 更多操作 → 失败通知设置」选择新运行最终失败时的通知目标。审批节点可以填写已注册的平台用户名并配置「待审批时自动通知」。收件人打开处理链接后登录，可查看本次审批的套件版本、SHA-256、DSM 兼容性和匹配该摘要的实机验证结果，再由指定账号提交批准或拒绝。流程跟踪会记录提交时间、账号和意见。待审批和失败通知在流程状态写入后异步投递，渠道未受理时最多尝试三次。投递状态可在「流程跟踪 → 自动通知记录」查看。

在「调度任务 → 执行记录」查看该入口的每次触发，包括成功入队、无可构建版本、同版本跳过及检查失败。点击「流程跟踪」后可以检索节点事件，点击构建节点可查看 HTTP Worker 当前阶段、最近心跳、实时日志及历史尝试的归档。流程跟踪分别显示首次领取时间、完成时间、首次排队耗时、执行耗时和审批等待。首次领取时间从新版启用后开始采集，缺少实际开始记录的历史任务留空。旧任务使用对应 Worker 当时保存的日志。HTTP Worker 预检显示在「系统设置」。

在「构建与上游 → 运行监控」按项目、状态、触发方式和北京时间入队日期查询跨项目运行。默认显示活动或失败的运行，可筛选「待人工审批」查看当前节点、指定账号及等待时间。普通用户和管理员均可从「待我审批」打开指派给自己的待办。

运行跟踪页中的「取消本次运行」可停止排队、等待或执行中的运行。取消会停止后续节点、传播到未结束的子流程，并取消仍在队列中的构建任务。已被 Worker 领取的构建在下一次心跳后开始停止，退出前运行显示「取消中」。其他活动运行仍在使用的共享构建会继续执行。已生成的产物、已经提交的更改和历史日志仍可查看，未发送的待审批通知会停止投递。此操作针对选中的运行，后续调度仍按原设置执行。

在「构建与上游 → 日志检索」输入关键词，可按项目、日志来源和北京时间日期范围筛选。节点日志按命中的消息显示，构建日志按尝试显示第一个命中片段，并可从结果下载仍保留的完整归档。旧记录只有阶段预览时，也能检索其已保存的输出。

「套件发布 → 上传安装包 → 失败上传记录」可按文件名、账号、原因和错误码查询。历史仅记录平台收到并处理的上传请求，记录文件名和诊断，不保留失败文件。

在「资源来源 → 第三方套件源」勾选「下载时使用该套件源的令牌」，可在每次运行时使用当前保存的令牌下载。令牌只随发往已确认源主机的下载请求发送；更换或重新确认源后，需要再次勾选。

调度检查失败时可在原记录旁点「重新检查」。补查保留原记录和原定触发时间，继续使用流水线的版本去重规则。通知投递失败时可在「自动通知记录」重发选中的一条，必要时填写本次收件人。认证、收件人格式等明确的配置失败会直接显示原因，网络超时、限流等临时失败会自动重试。

构建详情显示实际 Worker 排队耗时，以及 Worker 已记录的取码、构建、组包和校验等阶段耗时。升级前未保存的领取时间留空，旧阶段耗时继续可查。

### AI 服务部署配置

登录管理工作台后，在「AI 配置」选择 OpenAI 兼容或 Anthropic Messages 协议，再设置服务地址、模型和超时。Anthropic 预设地址为 `https://api.anthropic.com/v1`，也可填写提供同一协议的自定义 HTTPS 地址。已有服务默认使用 OpenAI 兼容协议。管理员接口 `GET /api/admin/ai/providers` 查看配置，`PUT /api/admin/ai/providers/{name}` 保存，包括 `protocol` 字段。

部署时通过 `SPK_AI_MASTER_KEY` 提供 64 位小写十六进制随机主密钥。API Key 在保存时写入并加密存入 SQLite，管理接口仅显示是否已配置。已保存密钥的服务修改地址或协议时，须同时提供对应的密钥。

使用 `POST /api/admin/ai/providers/{name}/check` 检查所选模型。OpenAI 兼容服务查询 `/models`，OpenRouter 官方地址可在配置密钥前查询公开目录并精确匹配模型 ID。Anthropic Messages 使用已配置的密钥查询 `/models/{model_id}`，接受服务返回的模型别名解析结果。JSON 输出、工具调用及候选配方需要配置密钥。 [OpenRouter 模型目录](https://openrouter.ai/docs/api/api-reference/models/list-all-models-and-their-properties) · [Anthropic 模型查询](https://platform.claude.com/docs/en/api/models/retrieve) · [Anthropic Messages](https://platform.claude.com/docs/en/api/messages/create)

通过同一服务配置的 `POST /api/admin/ai/providers/{name}/check-json` 和 `POST /api/admin/ai/providers/{name}/check-tools` 分别检查 JSON 响应和工具调用格式。两项检查使用固定测试请求。工具检查只核对返回的工具名及参数。

在「流水线编排」选中已检测提交的项目，从「构建与测试」打开构建子画布，通过「AI 候选配方」选择模型服务并补充必要信息。平台发送固定提交的静态分析和补充说明。可另外保存项目的首选及备用服务顺序，配置每日调用上限（按 UTC 计日）和单次输出令牌上限，每次尝试均计入预算。手动选择服务时，单次生成上限为 1600 个输出令牌。原生建议可带入新修订编辑区，固定镜像由管理员填写，套件信息和脚本需要检查后单独保存、审批及入队。

部署时可通过环境变量 `SPK_AI_RECIPE_RATES` 配置每百万输入和输出令牌的单价。服务名和模型名须与工作台配置完全一致，同一组合配置一次，币种使用 ISO 4217 代码。以下为示例费率。

```dotenv
SPK_AI_RECIPE_RATES='[{"provider":"示例服务","model":"example-model","currency":"CNY","inputPerMillion":0.8,"outputPerMillion":1.6}]'
```

「查看调用记录」按当前配置费率和服务报告的输入、输出用量计算预估金额。缺少匹配费率或任一用量时显示「费用未知」。缓存折扣和实际账单以服务方为准。修改费率后重启 Java 服务生效，查询旧调用时也按当前费率计算。省略该变量即可关闭估算，配置格式错误时服务启动会报告配置错误。

按项目设置每日估算费用阈值时，在部署环境填写 `SPK_AI_RECIPE_DAILY_BUDGETS` 并重启服务。项目 ID 可从其管理接口获取，币种须与项目使用的首选及备用模型费率一致。以下为示例。

```dotenv
SPK_AI_RECIPE_DAILY_BUDGETS='[{"projectId":"项目ID","currency":"CNY","amount":5}]'
```

候选配方和失败修复共用此阈值。每次请求前，平台在同一 SQLite 写事务中预留调用并核算当天已发起的其他调用。达到阈值返回 `0050020`。已有调用仍在执行、未报告完整用量，或模型缺少同币种费率时，返回 `0050021`。两种拒绝均不会保留本次预留，也不会切换备用服务。结算日按 UTC 划分。阈值使用此前调用的上报用量，最后一次已发出的请求仍可能使当日估算超过阈值。实际账户账单以模型供应商记录为准。

「上游项目」会回读当前固定提交的仓库分析。再次分析失败时保留此前成功报告，并显示失败摘要、错误码和时间。项目改用其他仓库、提交或访问配置后，按新候选重新分析。管理员接口为 `GET /api/admin/upstream/projects/{id}/analysis?commitSha=...`。

管理员密码以哈希保存在 `spk_admin_accounts`。新部署设置随机 64 位十六进制 `SPK_ADMIN_SETUP_TOKEN`，启动后在管理工作台注册首个账号，该账号获得管理员角色。首个账号注册后，其他用户仍可从同一个入口注册，系统赋予普通用户角色。既有部署可继续使用数据库账号，初始化环境变量不会重置已有密码。旧部署需要兼容原环境变量时，空库还可由 `ADMIN_USER` 与 `ADMIN_PASSWORD` 初始化账号。

角色组和菜单授权留作后续扩展。后续由角色加入角色组，组关联系统和菜单权限。当前系统使用管理员角色保护管理接口，未开放角色组管理。

### HTTPS Git 项目检测

GitHub 公开项目通过 GitHub API 预览和检测版本，优先使用项目选定的 API 凭证，未指定时继承平台的上游检查设置。绑定源码拉取凭证的项目和其他 HTTPS Git 仓库可以检测指定分支或 Tag。服务端需要 `/usr/bin/git`，容器镜像包含该依赖。通过 `SPK_GIT_ALLOWED_ORIGINS` 配置允许访问的 HTTPS 来源，多个来源用逗号分隔，默认是 `https://github.com`。来源包含主机及非默认端口，不带路径。Git 请求禁止重定向。使用内部证书机构时，可在平台和 Worker 的运行环境中分别将 `SPK_GIT_CA_FILE` 指向可读取的 PEM CA 证书文件，Git 继续验证服务器证书和主机名。使用 Compose 时，通过部署覆盖文件将 CA 证书以只读方式挂载到容器，并将 `SPK_GIT_CA_FILE` 设为容器中的路径。

凭证加密使用 `SPK_GIT_CREDENTIAL_MASTER_KEY`，请配置独立生成的 64 位小写十六进制密钥并纳入部署备份。管理员可在上游项目页面选择凭证，然后预览或保存配置。项目保存接口通过 `credentialId` 绑定凭证。升级时请同时更新平台与 Worker。Worker 使用有效任务租约向本机 API 获取凭证，凭证只传给 Git 拉取进程。

### 私有验收套件

在部署环境中设置 `SPK_PRIVATE_PACKAGE_IDS`，用逗号分隔需要限制公开发布的包标识。BookOrbit 私有验收使用 `SPK_PRIVATE_PACKAGE_IDS=bookorbit-native`。受限套件可入库、审核和供管理员下载验收。平台拒绝手动及自动公开发布，并从公开目录、DSM 源与公共下载接口排除该包标识。

# 工作台管理与集成

[文档导航](../README.md) · [工作台与发布](README.md) · [部署](../operations/operations.md) · [流水线配置](../projects/configuration.md)

## 账号与权限

账号密码以哈希保存在 `spk_admin_accounts`。新部署设置随机 64 位十六进制 `SPK_ADMIN_SETUP_TOKEN`，启动后在管理工作台注册首个账号，该账号获得管理员角色。首个账号注册后，其他用户仍可从同一个入口注册，系统赋予普通用户角色。既有部署可继续使用数据库账号，初始化环境变量不会重置已有密码。旧部署需要兼容原环境变量时，空库还可由 `ADMIN_USER` 与 `ADMIN_PASSWORD` 初始化账号。

管理员在「系统管理 → 账号设置」修改密码，在「账号审计」查看账号相关操作。普通用户可以处理分配到自己的审批。当前工作台没有角色组和菜单授权编辑器。

平台会话默认空闲 30 分钟超时，服务重启后需要重新登录。登录失效不会将原运行标记为失败。重新登录后先从「运行监控」核实运行状态，避免重复提交。

## 系统设置

原系统设置已分到以下菜单。「系统管理 → 部署信息」提供各配置页入口。

| 菜单 | 可以配置或查看的内容 |
| --- | --- |
| 项目与流水线 | 上游资源、流水线编排、调度任务和审批 |
| 运行监控 | 构建记录、平台事件、日志检索、Worker 节点和主机状态 |
| 构建资源 | 工具目录、项目构建环境、镜像缓存、Docker 资源、依赖归档和存储 |
| 网络与下载 | 服务连接与代理、[依赖源](../operations/dependency-sources.md)、锁文件镜像与时限、[源码与依赖获取](../operations/resources.md)、Git 凭证 |
| 构建配置 | 环境预设、语言与工具规则、目录与上传设置、Worker 与队列、定时检查与发现 |
| 发布配置 | 套件签名、校验与发布保护、保留与归档 |
| 通知与告警 | 通知配置、告警与通知重试 |
| AI 配置 | 模型服务、计费与预算、MCP、Skill |
| 系统管理 | 账号设置、成员授权、账号审计和部署信息 |

有修订号的自动化设置保存时会检查版本。遇到其他管理员已保存的提示时，重新载入后再改。回退会写入新修订，镜像令牌独立管理。

- **依赖源**　选择依赖类型，在每条出口单独指定代理。用「检测超时」调整平台连接和文件验证的时限。
- **锁文件镜像与时限**　先登记 HTTPS 镜像并测试连接，再添加来源规则，将 npm 或 Python 锁文件的原站映射到目标，启用并保存策略。目标需要提供相同路径和内容。连接测试只检查站点响应，下载时仍逐个核对摘要。使用部署白名单或代理的实例按部署授权选择目标。令牌仅交给相应目标，建议设置独立的 `SPK_DEPENDENCY_MASTER_KEY`，未单独指定时沿用 Git 凭证主密钥。替换或清空令牌后，旧策略不会恢复原凭据。
- **构建环境**　「工具目录」可预览匹配、核验目录、同步缓存并查看近期流水线锁定记录。「环境预设」维护可共享的执行器、镜像、工具与资源上限。「镜像缓存」「依赖归档」「资源与存储」分别管理执行输入和容量。预览不触发构建。新项目从「项目与流水线 → 上游资源」自动接入。
- **修订与复核**　预设更新不会改写已有配方。带自动匹配标记的预设在新提交仍满足旧锁时继续复用，超出约束后只在兼容预设中重选。手动固定镜像、未标记的旧步骤和绑定固定依赖归档的预设需要重新选择并保存修订。详见[预设与修订的适用范围](../operations/network.md#四预设和修订如何复核)。
- **队列与重试、运行监控告警**　排队默认上限 180 分钟，符合条件的调度补试默认最多 2 次。已执行发布、通知等写操作时不自动重放。监控页显示连续失败、延误、缓存空间及投递异常，外部通知通过流水线或通知连接配置。
- **静态校验与供源预览、署名与发布保护**　静态固件与审批节点的实机证据要求分开。修改默认值后核对已有节点，已明确填写的值继续有效。页面可追加受保护套件，部署锁定的清单保持生效。
- **定时检查与发现**　上游检查和目录发现可分别设置包含秒的六段 cron 表达式。留空继承，填 `-` 停用。保存后核对时区、下次执行和检查记录。单条流水线的入口调度独立配置。
- **连接、通知与重试**　可调整 SMTP 连接与读写时限、Webhook 和 MCP 请求时限、目录和包下载时限、投递次数及退避。可停用授权的工作流 HTTP 目标。历史通知沿用入队时的次数上限，重投时核对原投递记录。
- **AI 计费与每日预算**　按提供方、模型及币种设置每百万输入和输出令牌价格，按 UTC 自然日统计。普通流水线不依赖模型服务。

「网络与下载 → 服务连接与代理 → 网络出口」分别管理 Git 源码、GitHub API 与发行附件、工具版本目录、Docker 镜像拉取、编译依赖和第三方套件源。部署方用 `SPK_APPROVED_PROXIES` 登记无认证 HTTP CONNECT 代理，用 `SPK_TOOLCHAIN_MIRRORS` 登记可信镜像站。管理员选择出口并测试，保存后新请求和新租约使用新策略。页面登记的公共依赖镜像要求直连。镜像令牌留空会保留，清除时需勾选清空。

需要更换版本目录时，从「构建资源 → 工具目录」检测站点的标签、架构、摘要和下载能力，核验通过后启用。切换目录和选择 Worker 拉取镜像的站点是两次独立操作。授权变量、验证步骤、离线边界与错误码见[构建网络、版本目录与离线复用](../operations/network.md)。

在「通知与告警 → 告警与通知重试」设置告警检查间隔和 Webhook 投递检查间隔，默认分别为 60 秒和 30 秒。详见[运行参数](../operations/runtime-settings.md)。需要外部告警时订阅 `OPERATIONS` 平台事件，核对首次告警和恢复事件。

仓库的 Compose 模板只传递显式映射的环境变量。自定义依赖源、工作流 HTTP 连接和发布保护清单等需按部署方式确认实际注入，不能仅凭宿主机的 `.env` 判断生效。

管理台「系统管理 → 部署信息」显示生效的公开源前缀、安装包目录和上传上限。部署可通过 `SPK_PUBLIC_BASE_URL`、`SPK_STORAGE`、`SPK_MAX_UPLOAD_FILE_SIZE` 和 `SPK_MAX_UPLOAD_REQUEST_SIZE` 配置，修改后重启服务。单文件和单次请求上限默认均为 1 GiB。调整为大文件上传时，单次请求上限还需容纳 multipart 请求开销。

在「发布配置 → 保留与归档」可预览并归档超期且无引用的草稿。归档保留原安装包和操作记录。需要再次发布时，先在「安装包列表」恢复为草稿。恢复期可在「保留与归档」设置，留空沿用 `SPK_ARCHIVE_RECOVERY_DAYS`，默认 30 天。期满后，管理员可以手动清理原 SPK 和派生索引。清理会再次核对引用，保留套件记录及操作历史，失败后可以重试。

## 通知与事件

| 需求 | 入口 |
| --- | --- |
| 在流程中的指定位置发消息 | 「通知与告警 → 通知配置」保存连接，再在画布添加通知节点 |
| 告知审批人，或在最终失败时通知 | 审批节点或流水线的失败通知设置 |
| 将平台事件推送给外部系统 | 「运行监控 → 平台事件」的 Webhook 通道 |

### 流水线通知连接

在工作台的「通知配置」保存可复用的连接和默认收件人。可选通用 Webhook、SMTP 邮件、企业微信应用、企业微信群机器人、飞书自定义机器人、Synology Chat、Telegram、IYUU 和 WxPusher。节点内选择已有连接并编辑模板，使用「插入系统字段」来插入流水线名称、节点、执行摘要、状态或处理链接。

通用 Webhook 和 Synology Chat 使用 HTTPS。通用 Webhook、Synology Chat 和 SMTP 的自定义目的主机需要在部署变量 `SPK_WEBHOOK_ALLOWED_HOSTS` 中登记。SMTP 支持 587（STARTTLS）和 465（TLS），使用发件人邮箱登录。连接凭证使用 `SPK_WEBHOOK_MASTER_KEY` 加密保存。连接保存后可点「发送测试」，使用默认收件人或填写本次测试的收件人。测试和运行记录会显示渠道是否受理，以及允许列表、连接、TLS、认证等可识别的失败原因。第三方消息格式见各服务文档。 [飞书自定义机器人](https://open.feishu.cn/document/client-docs/bot-v3/add-custom-bot) · [Synology Chat](https://kb.synology.com/en-au/DSM/help/Chat/chat_integration?version=6) · [Telegram Bot API](https://core.telegram.org/bots/api#sendmessage) · [IYUU](https://iyuu.cn/article/3)

在「流水线编排 → 更多操作 → 失败通知设置」选择新运行最终失败时的通知目标。审批节点可以填写已注册的平台用户名并配置「待审批时自动通知」。收件人打开处理链接后登录，可查看本次审批的套件版本、SHA-256、DSM 兼容性和匹配该摘要的实机验证结果，再由指定账号提交批准或拒绝。流程跟踪会记录提交时间、账号和意见。待审批和失败通知在流程状态写入后异步投递，渠道未受理时最多尝试三次。投递状态可在「流程跟踪 → 自动通知记录」查看。

### 平台事件 Webhook

默认关闭。设置 `SPK_WEBHOOK_URL` 为受信 HTTPS 接收地址，并用 `SPK_WEBHOOK_CATEGORIES` 指定逗号分隔的 `UPSTREAM`、`EXTERNAL` 或 `PACKAGE`。可在部署环境中设置 `SPK_WEBHOOK_TOKEN` 作为 Bearer 令牌。启用后，新事件以 JSON POST 投递，字段为事件 ID、分类、对象 ID、结果、业务错误码及毫秒时间戳。请求携带 `Idempotency-Key`，接收方可据此去重。临时错误最多尝试三次，投递状态保存在 SQLite。

在部署环境配置逗号分隔的 `SPK_WEBHOOK_ALLOWED_HOSTS` 后，管理员可在「平台事件 → Webhook 投递状态」配置最多 10 个独立通道。设置 `SPK_WEBHOOK_MASTER_KEY` 为独立的 64 位小写十六进制密钥可加密保存通道令牌。变更接收 URL 会清除旧令牌并隔离旧投递。停用通道会暂停后续投递，保存配置不会发送测试消息。

## AI 服务部署配置

普通流程可以不启用 AI。工作台主动调用外部模型或工具时，在「模型服务」「MCP 服务」和「Skill」维护配置。外部客户端要查看平台运行或触发已保存流程时，请使用下方的「MCP 接入令牌」。

登录管理工作台后，在「AI 配置」选择 OpenAI 兼容或 Anthropic Messages 协议，再设置服务地址、模型和超时。Anthropic 预设地址为 `https://api.anthropic.com/v1`，也可填写提供同一协议的自定义 HTTPS 地址。已有服务默认使用 OpenAI 兼容协议。管理员接口 `GET /api/admin/ai/providers` 查看配置，`PUT /api/admin/ai/providers/{name}` 保存，包括 `protocol` 字段。

部署时通过 `SPK_AI_MASTER_KEY` 提供 64 位小写十六进制随机主密钥。API Key 在保存时写入并加密存入 SQLite，管理接口仅显示是否已配置。已保存密钥的服务修改地址或协议时，须同时提供对应的密钥。

使用 `POST /api/admin/ai/providers/{name}/check` 检查所选模型。OpenAI 兼容服务查询 `/models`，OpenRouter 官方地址可在配置密钥前查询公开目录并精确匹配模型 ID。Anthropic Messages 使用已配置的密钥查询 `/models/{model_id}`，接受服务返回的模型别名解析结果。JSON 输出、工具调用及候选配方需要配置密钥。 [OpenRouter 模型目录](https://openrouter.ai/docs/api/api-reference/models/list-all-models-and-their-properties) · [Anthropic 模型查询](https://platform.claude.com/docs/en/api/models/retrieve) · [Anthropic Messages](https://platform.claude.com/docs/en/api/messages/create)

通过同一服务配置的 `POST /api/admin/ai/providers/{name}/check-json` 和 `POST /api/admin/ai/providers/{name}/check-tools` 分别检查 JSON 响应和工具调用格式。两项检查使用固定测试请求。工具检查只核对返回的工具名及参数。

### 从建议生成草稿

1. 在「AI 配置 → 模型服务」设置协议、HTTPS 地址和 API Key。点击模型刷新按钮，从实际目录搜索并多选模型，指定默认模型。编辑时留空沿用已保存的密钥，眼睛按钮控制本次输入的可见性。
2. 如需外部资料，在「AI 配置 → MCP 服务」填入 Streamable HTTP 地址及可选的访问令牌，刷新工具列表并勾选允许使用的只读工具。在「AI 配置 → Skill」可以查看内置说明和维护补充的 Markdown Skill。 [MCP 传输规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
3. 在主画布打开「更多操作 → AI 生成流水线」，或在脚本编辑器点「AI 生成」。选择模型并描述来源、目标和发布条件。按需勾选补充 Skill 和 MCP 服务。平台使用节点目录和已审批配方生成草稿。
4. 查看结果后点击「应用到画布」或「应用到编辑器」。补齐缺少的配方、镜像、地址或摘要。外部来源仍需在「资源来源」确认后才能保存。随后使用画布的保存、审批和运行入口。

在「流水线编排」选中已检测提交的项目，从「构建与测试」打开构建子画布，通过「AI 候选配方」选择模型服务并补充必要信息。平台发送固定提交的静态分析和补充说明。可另外保存项目的首选及备用服务顺序，配置每日调用上限（按 UTC 计日）和单次输出令牌上限，每次尝试均计入预算。手动选择服务时，单次生成上限为 1600 个输出令牌。原生建议可带入新修订编辑区，固定镜像由管理员填写，套件信息和脚本需要检查后单独保存、审批及入队。

### 费用和预算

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

「上游资源 → Git 项目配置」会回读当前固定提交的仓库分析。再次分析失败时保留此前成功报告，并显示失败摘要、错误码和时间。项目改用其他仓库、提交或访问配置后，按新候选重新分析。管理员接口为 `GET /api/admin/upstream/projects/{id}/analysis?commitSha=...`。

## 外部工具通过 MCP 接入工作台

管理员在「AI 配置 → MCP 接入令牌」选择一个项目、有效期和权限。新令牌默认只读，有效期默认 90 天，可设为 1 至 365 天。只在签发后显示一次明文，工作台保存摘要。撤销后，客户端的下一次请求即失效。更换令牌时先签发并更新客户端，再撤销旧令牌。

在支持自定义请求头的 MCP 客户端配置工作台所示 HTTPS 地址（路径 `/api/public/mcp`）、Streamable HTTP 和 `Authorization: Bearer <Token>`。该服务面向服务端客户端，支持版本 2026-07-28、2025-11-25、2025-06-18 和 2025-03-26。接口使用工作台签发的 Bearer 令牌。

- `get_project`、`list_runs`、`get_run`、`search_logs`、`get_artifact` 查询令牌所属项目。
- `start_workflow` 仅在勾选「允许触发流水线」后开放。调用方需提供 `requestId`，重试同一次操作时使用相同标识。可选的 `entryId` 指定项目已启用的手动入口。运行会按已保存的配置继续，包括自动审批和发布。
- 本地应用归档仍从平台的文件上传入口发起。上传创建运行后，可用上面的 MCP 工具跟踪运行及生成的 SPK。

## 管理端常用接口

管理接口需要管理员会话。先读取 `GET /api/public/csrf` 并保存会话相关 Cookie，向 `POST /api/login` 提交表单字段 `username` 和 `password`。登录及后续写操作按 `GET /api/public/csrf` 返回的 `headerName` 和 `token` 设置验证请求头。

| 功能 | 方法和路径 | 参数或返回值 |
| --- | --- | --- |
| 安装包列表 | `GET /api/admin/packages` | 套件、版本、来源、维护者、描述和入库时间 |
| 构建配方目录 | `GET /api/admin/builds/recipes` | 标识、版本、来源修订、发布者及时间 |
| 发布配方版本 | `POST /api/admin/builds/recipes` | JSON 字段 `recipeKey`、`projectId`、`revisionId`，来源修订须已审批 |
| 读取配方步骤 | `GET /api/admin/builds/recipes/{key}/{version}` | 读取指定版本的构建步骤与 SPK 打包来源 |
| 设备预检与限时供源 | [按设备验收候选包](publishing.md#按设备验收候选包) | 登记结果时核对设备和采集时间 |
| 渠道与分批供源 | `GET /api/admin/release-channels?packageId=...` | 读取订阅状态，[预览并提交](release-channels.md) |
| 容量统计 | `GET /api/admin/storage` | [查看存储、阈值与清理预览](../operations/storage.md) |
| [手动发布](device-targets.md#手动发布-noarch-套件) | `POST /api/admin/packages/{id}/publish` | `noarch` 可传依赖检查设备，含 `deviceId`、`model`、`architecture`、`firmware` |
| 发布历史 | `GET /api/admin/packages/{id}/publication-history` | 指定安装包的操作记录 |
| 当前供源 | `GET /api/admin/repository/ds920-plus/{packageId}/offered-version` | 当前兼容版本和自动发布暂停状态 |
| 回退供源 | `POST /api/admin/repository/ds920-plus/{packageId}/rollback` | 表单字段 `artifactId` 为目标历史安装包，`expectedVersion` 为刚查询到的供源版本 |
| 恢复自动发布 | `POST /api/admin/repository/ds920-plus/{packageId}/resume-auto-publication` | 恢复后续定时任务使用的既有发布规则 |

回退成功会暂停该套件的自动发布。如果当前供源版本在确认期间发生了变化，接口返回 HTTP 409。重新查询供源版本后可再次提交。回退影响套件源后续提供的版本，NAS 已安装的版本仍需独立处理。

平台 JSON 接口通常返回 `code`、`msg`、`errorCode` 和 `data`，成功码是字符串 `"0"`。下载响应、DSM 协议和 MCP 使用各自的格式。调用示例可参考[工作台请求封装](../../web/src/api/request.ts)。

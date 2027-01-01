# 24 个公开仓库的自动构建与包内验证

[开发与验证](README.md) · [运行命令和支持范围](../operations/cold-delivery.md) · [上次固定输入复验](git-build-recheck.md)

## 上次由人提供的输入

上次验证脚本按项目序号选工具和镜像。22 和 24 明确填写了子目录，18 指定了 Go 命令目录，16 另行准备了子模块。测试人员还选了原生编译命令、Node 运行文件、Maven 入口、各类依赖准备方式和验收动作。仓库能用这些输入编过，只能证明选定的目标可用。

本次给平台独立 Worker 的每条输入只有 GitHub 仓库标识。Worker 自行获取默认分支当前提交，按标准清单和静态源码识别一个目标，准备依赖、构建、组包、重新打开包体并运行验证。没有引用旧的源码目录、依赖缓存、组包结果或运行结论。工具目录提供按语言共用的可信镜像和 Composer 工具的固定摘要。Docker 可使用已核验的工具镜像，工具版本在新容器里实测。

## 逐项处理

序号与下方本批次结果对应。表中的目录和选项均由 Worker 自行识别。

| 序号 | 上次要指定或事先处理的内容 | 本次采用的通用规则及核对范围 |
| --- | --- | --- |
| 1–4 | Python 环境、构建依赖和库调用 | 从项目声明、锁文件和构建后端解析 wheel 输入。包内离线安装、检查依赖，按可用接口调用 WSGI、命令分发、路由和请求构造 |
| 5 | 无固定版本的 Python 依赖、服务入口 | 从静态元数据解析兼容版本并校验 wheel，读取控制台入口的帮助信息，确认支持监听参数后启动两次 |
| 6 | npm 旧锁、运行依赖被标为开发依赖 | 按运行依赖图核对固定包，用声明的可执行入口提供随机测试文件 |
| 7 | pnpm 管理器、构建输出和启动命令 | 校验项目声明的管理器版本和摘要，冻结依赖，按启动声明检查文件服务 |
| 8 | 编译脚本和输出目录 | 从构建命令和模块入口推导分发目录，解包后用随机文本验证渲染 |
| 9 | 缺少 npm 锁、框架没有常驻入口 | 从发布清单求解生产依赖并生成临时锁，以临时路由检查包内框架 |
| 10 | 前后端产物、原生扩展、数据库目录 | 按构建和启动声明收集运行文件，使用兼容的 Node 环境。识别数据库选项后验证两次启动、SQLite 文件、表及完整性 |
| 11–12 | PHP 类目录、无锁的生产依赖和 Composer 工具 | 从自动加载映射收集源文件，按工具摘要、固定提交和 Git 文件树校验生产输入。运行时验证渲染或路由参数及未命中结果 |
| 13 | 单文件 C 库的编译和加载 | 按 CMake 声明识别同名单源库，用 GCC 生成动态库，加载并调用公开版本函数 |
| 14 | Make 目标和文件服务参数 | 识别唯一默认目标，按命令帮助选择监听参数并验证随机内容 |
| 15 | 头文件库的使用方 | 从接口库声明识别头文件，使用 G++ 检查语法，再用包内头文件编译并运行构造和状态测试 |
| 16 | Autotools 源码和子模块 | 按构建声明识别子目录，读取 Git 固定的子模块提交并校验，编译后执行 JSON 过滤 |
| 17–19 | Go 主程序、不同 Go 版本、模块下载 | 识别根入口或唯一命令，按版本声明选择通过探测的镜像。文件服务两次读取随机内容，报告程序仅处理本地合成数据 |
| 20–21 | Cargo 二进制和离线依赖 | 依据清单与锁选择目标、校验依赖并离线编译。验证文件服务或命令行文件内容 |
| 22 | 多个 Spring Boot 示例中的目标 | 用静态启动类、GET 路由和测试证据选出唯一目标，运行离线 Maven 生命周期，提取唯一可执行 JAR |
| 23 | Maven 版本区间、插件、父级依赖以及服务入口 | 优先可启动的根模块，解析依赖并双源核对，按包内 JAR 检查两次启动。检查范围以实际测试日志为准 |
| 24 | 多个 Go 示例中的工作目录 | 从子模块找出唯一不依赖外部服务的独立 HTTP 示例，编译后检查两次请求 |

## 本次验证范围

包体是专用于验证的 SPK，包含拒绝安装、升级和启动的 DSM 钩子。运行容器只挂载新包，使用已核验的工具环境。服务测试两次启动，库和命令行测试可执行行为。单文件 C/C++ 检查未执行完整 CMake 工程。库加载、回环 HTTP 及命令输出检查不能代替每个产品的业务功能测试。多个可行目标无法区分、来源未获信任、摘要不符或没有可用运行断言时会失败。此流程不触发生产调度、发布、DSM 安装或升级。

## 来源与限制核对

- 与历史表列出的固定提交对照，Bottle、marked、Uptime Kuma、cpp-httplib、jq、Caddy 和 bat 的提交已发生变化。此对照仅用于说明版本变化，未向 Worker 输入历史提交。
- Go 的公共候选中，满足要求的目标可继续使用 1.26.12。Caddy 的最低版本为 1.27.0，自动选中 1.27.5。按 SHA-256 复核本次落盘内容，Caddy 的 474 个文件对应 460 份不同内容，Vegeta 的 141 个文件对应 125 份。日志里的 14 和 16 次缓存命中来自各自本轮的重复内容。
- jq 使用父提交锁定的子模块，校验提交为 `4ef89209a239c1aea328cf13c05a2807e5c146d1`。Slim 的 7 个生产依赖通过 Git 树核对，未使用 REST 文件树查询。serve 的 pnpm 依赖下载发生 TLS 断连，自动重试后核对了 629 个文件。
- Java 两个项目按独立来源分别核对 479 和 1,170 个 Maven 路径。gs-spring-boot 的 2 项测试均通过。spring-petclinic 的 84 项上游测试通过 80 项，隔离容器没有 Docker 接口，PostgreSQL 与 MySQL 的容器集成测试各跳过 2 项。包内 JAR 两次启动并响应 HTTP 200，不代表这 4 项测试通过。

## 同一批次的核验记录

北京时间 2027-01-01 03:37:50 至 2027-01-01 03:50:11，目标 `linux/amd64`，独立批次 `8565f2d9dafa43b292a0251f23b5f671`。每一行使用本次抓取的具体提交，最新指抓取时默认分支的 HEAD。

本地工作树的 Worker 运行清单摘要为 `eb1b04f4bf658ceb8166914a4799b1d0591ee68e583f51069654f395471df738`。开始与结束时一致，逐文件核对了本轮运行目录和工作树。

共 24 个项目，全流程通过 24 个。其中 11 个服务或服务示例、10 个库或框架、3 个命令行应用。每个通过项都完成了包体与构建输出逐文件比对，应用探针在另一个容器中从包内执行。

服务端的 `ColdDeliveryTest` 逐项读取本批 Git 对象，使用正式 SPK 入库检查器检查包体，并核对运行标记唯一性、阶段时序和文件摘要。24 项均通过。没有执行生产发布。

| 序号 | 仓库和本次提交 | 工具及识别结果 | SPK 大小 | 包内验证 |
| ---: | --- | --- | ---: | --- |
| 1 | [pallets/flask · 49943b5a9](https://github.com/pallets/flask/tree/49943b5a94413a530761350f04e896f76e8d620e) | `python · Flask` | 700.0 KiB | WSGI 请求和响应 |
| 2 | [pallets/click · fb0a8e1a6](https://github.com/pallets/click/tree/fb0a8e1a6283e5267478120a6cc0a01909fff3b0) | `python · click` | 210.0 KiB | 命令分发 |
| 3 | [bottlepy/bottle · 19c42de88](https://github.com/bottlepy/bottle/tree/19c42de886f69dafe27f46cf4b0e60c61206277b) | `python · bottle` | 140.0 KiB | 路由回调 |
| 4 | [psf/requests · c184a0aa7](https://github.com/psf/requests/tree/c184a0aa7339f34552864ca8adcd1b9b5191e9ea) | `python · requests` | 720.0 KiB | HTTP 请求构造 |
| 5 | [simonw/datasette · fa8ff0888](https://github.com/simonw/datasette/tree/fa8ff0888421c6a68da33ac223072d0afbbc7462) | `python · datasette` | 8.47 MiB | HTTP 服务两次启动 |
| 6 | [http-party/http-server · 0d3b7bb5b](https://github.com/http-party/http-server/tree/0d3b7bb5b6e8a59fd450ae2dca65870009cfcd8b) | `npm · bin/http-server` | 1.12 MiB | HTTP 服务两次启动 |
| 7 | [vercel/serve · fdb65e3ab](https://github.com/vercel/serve/tree/fdb65e3ab49518711d5f6019e30c0e2f0bb7aebe) | `pnpm · build/main.js` | 640.0 KiB | HTTP 服务两次启动 |
| 8 | [markedjs/marked · 91c6660ed](https://github.com/markedjs/marked/tree/91c6660ed7171f2170a164c160dc848feb71411a) | `npm · lib/marked.esm.js` | 320.0 KiB | 文本解析两次 |
| 9 | [expressjs/express · 2b4068713](https://github.com/expressjs/express/tree/2b40687138943154feb41dbf378b3c795db54c72) | `npm · index.js` | 670.0 KiB | 临时路由两次请求 |
| 10 | [louislam/uptime-kuma · f890e8941](https://github.com/louislam/uptime-kuma/tree/f890e8941de7c53c782f225b5ed4012b097bd699) | `npm · server/server.js` | 51.74 MiB | HTTP 服务两次启动，SQLite 完整性 |
| 11 | [erusev/parsedown · 4e433a8d5](https://github.com/erusev/parsedown/tree/4e433a8d57078645b55d21fd12c887d3ba6ca01e) | `composer · .` | 110.0 KiB | 自动加载和渲染 |
| 12 | [slimphp/Slim · ac00f5b24](https://github.com/slimphp/Slim/tree/ac00f5b242be32668e39e11c72cf301b97bec331) | `composer · .` | 160.0 KiB | 路由参数和未命中 |
| 13 | [DaveGamble/cJSON · 6d9f2443a](https://github.com/DaveGamble/cJSON/tree/6d9f2443ab071f86e5d9b43025a40929ec41c46c) | `native · cJSON` | 110.0 KiB | 调用动态库版本函数 |
| 14 | [emikulic/darkhttpd · 71dd1e983](https://github.com/emikulic/darkhttpd/tree/71dd1e983d6b18b0d4cd6f80d07b7bb1e24c5df1) | `native · darkhttpd` | 110.0 KiB | 文件或 HTTP 服务两次启动 |
| 15 | [yhirose/cpp-httplib · 543d05270](https://github.com/yhirose/cpp-httplib/tree/543d0527058ee459f31bd69706462bb1089fca3a) | `native · httplib` | 300.0 KiB | 头文件编译及实例状态 |
| 16 | [jqlang/jq · d5574cd7c](https://github.com/jqlang/jq/tree/d5574cd7ce3ce9b0705c30246cdab317aa0b35e2) | `native · jq` | 1.21 MiB | JSON 过滤 |
| 17 | [m3ng9i/ran · 903da51a0](https://github.com/m3ng9i/ran/tree/903da51a0ec54f4827c085a8971bc91fddb0336a) | `go · . · 1.26.12` | 6.60 MiB | 文件或 HTTP 服务两次启动 |
| 18 | [caddyserver/caddy · 154872117](https://github.com/caddyserver/caddy/tree/154872117f6dbd77aba78cfa1f38bf1ca599099a) | `go · ./cmd/caddy · 1.27.5` | 38.40 MiB | 文件或 HTTP 服务两次启动 |
| 19 | [tsenart/vegeta · a5dcbf48a](https://github.com/tsenart/vegeta/tree/a5dcbf48acd83383d3687c3634ce067a54b06983) | `go · . · 1.26.12` | 9.06 MiB | 离线报告统计 |
| 20 | [svenstaro/miniserve · 5a3544d0b](https://github.com/svenstaro/miniserve/tree/5a3544d0b4c6d69ba0c41254a555517aff96ebbb) | `cargo · miniserve` | 17.33 MiB | 文件或 HTTP 服务两次启动 |
| 21 | [sharkdp/bat · df66b066c](https://github.com/sharkdp/bat/tree/df66b066cc8d9fb0213e3883872b495ba37731bd) | `cargo · bat` | 7.91 MiB | 文件内容输出 |
| 22 | [spring-guides/gs-spring-boot · 38a8f9898](https://github.com/spring-guides/gs-spring-boot/tree/38a8f98982d8055279709e1db1278d48be562412) | `maven · complete` | 19.04 MiB | JAR 两次启动并响应 200 |
| 23 | [spring-projects/spring-petclinic · 3be767b4d](https://github.com/spring-projects/spring-petclinic/tree/3be767b4d6ebde5e331302c546d31a3e6884737c) | `maven · .` | 57.54 MiB | JAR 两次启动并响应 200 |
| 24 | [golang/example · 7f05d2178](https://github.com/golang/example/tree/7f05d217867b2af52b0a28c6d1c91df97e1b5b39) | `go · helloserver · 1.26.12` | 4.59 MiB | 文件或 HTTP 服务两次启动 |

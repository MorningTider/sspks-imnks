# 24 个公开仓库的正式流水线验证记录

[开发手册](README.md) · [操作说明](../projects/automatic-verification.md) · [运行方式与核验规则](workflow-auto-verify.md)

**24/24 通过。** 2027-01-01 18:14:12 至 2027-01-01 18:36:38（北京时间），共 22 分 26 秒。仅统计本次新批次。开发过程中的失败批次及另做的 4 次并发复验均不计入。

## 运行条件

- 在本机启动本次构建的 Java 服务和 3 个 HTTP Worker，使用空数据库、新制品目录及新工作区。只向管理员接口提交下表仓库清单中的仓库地址，平台查询远端默认分支并锁定提交，自动建立 Git 和构建节点。没有传入指定的提交号、命令、目录、依赖或验收结果。
- 通过正式调度和租约执行。每次尝试全新取源和准备依赖，禁用跨任务的依赖缓存。同一尝试可合并相同文件，固定工具镜像可复用。构建和包内验证分别在两个断网 Linux amd64 容器中执行。依赖下载统计中有 8009 次成功请求，合计 1992.2 MiB，此数不含 Git 和工具镜像。
- 两个节点都须成功。独立按成功尝试核对 Git 提交、阶段顺序、SPK 文件大小和 SHA-256、运行回执、制品状态及禁止安装的脚本。项目、运行、任务、成功尝试、制品、包标识、包摘要和回执逐项唯一。
- 结果说明本次选中目标的验证通过。解释型项目执行对应语言的构建和打包，库按实际接口检查，服务按容器内响应检查。验证包仅用于检测，不能安装或发布。未操作生产 Mac 或群晖，未对外发布。

## 验证范围和问题处理

- 首轮有一个 Node 项目被平台的 ELF 架构检查拦截。依赖里同时提供了不同系统及架构的扩展。通用组包流程改为按目录和同一扩展的文件名前缀匹配目标平台，核对 ELF 头后才排除其他变体。缺少匹配文件或实际架构错误仍会失败。修复后，所有项目重新取源，Uptime Kuma 的新 SPK 中 7 个原生扩展均为 Linux x64。
- 两个 Maven 服务均从新 SPK 解包后独立启动两次，每轮均要求 HTTP 200 和非空响应。Spring Petclinic 的 Maven 日志给出 84 个测试，其中 80 个通过，PostgreSQL 和 MySQL 集成用例各跳过 2 个。此次没有验证这两种外部数据库连接。
- 统计覆盖目标程序、命令或库的实际调用，未遍历仓库内所有示例、服务和配置。仅支持能识别出明确目标的公开 GitHub 项目和本次可用的 linux/amd64 受信工具目录。没有为仓库指定入口或准备专属依赖。

## 逐项证据

各行均完成拉取、识别、准备依赖、离线构建、组包、包内运行和上传。入口列展示识别到的目录、模块或目标。耗时从成功尝试领取到进入上传阶段，不含排队。

| 仓库 | 提交 | 工具 | 目录或目标 | 秒 | SPK MiB | 包摘要前 12 位 | 结果 |
| --- | --- | --- | --- | ---: | ---: | --- | --- |
| pallets/flask | `49943b5a9441` | python 3.12.16 | `Flask` | 74.0 | 0.68 | `38fc93401833` | 通过 |
| pallets/click | `fb0a8e1a6283` | python 3.12.16 | `click` | 61.8 | 0.21 | `9b47f137a489` | 通过 |
| bottlepy/bottle | `19c42de886f6` | python 3.12.16 | `bottle` | 18.0 | 0.14 | `08fdff408a5a` | 通过 |
| psf/requests | `c184a0aa7339` | python 3.12.16 | `requests` | 28.9 | 0.70 | `d21e3bff79c1` | 通过 |
| simonw/datasette | `fa8ff0888421` | python 3.12.16 | `datasette` | 62.0 | 8.47 | `378420c6cf45` | 通过 |
| http-party/http-server | `0d3b7bb5b6e8` | npm / node 26.15.1 | `bin/http-server` | 24.1 | 1.12 | `2af658c8b922` | 通过 |
| vercel/serve | `fdb65e3ab495` | pnpm / node 26.15.1 | `build/main.js` | 221.3 | 0.62 | `1aa3287a018d` | 通过 |
| markedjs/marked | `91c6660ed717` | npm / node 26.15.1 | `lib/marked.esm.js` | 162.3 | 0.31 | `de66f0799dd2` | 通过 |
| expressjs/express | `2b4068713894` | npm / node 26.15.1 | `index.js` | 42.2 | 0.65 | `263b9b51b1bf` | 通过 |
| louislam/uptime-kuma | `f890e8941de7` | npm / node 26.15.1 | `server/server.js` | 293.8 | 50.90 | `f77508bfa28a` | 通过 |
| erusev/parsedown | `4e433a8d5707` | composer / php 8.4.29 | `.` | 8.4 | 0.11 | `cb1405efed01` | 通过 |
| slimphp/Slim | `ac00f5b242be` | composer / php 8.4.29 | `.` | 38.1 | 0.16 | `623482f8bcd2` | 通过 |
| DaveGamble/cJSON | `6d9f2443ab07` | gcc 12.2.0 | `cJSON` | 5.8 | 0.11 | `04adbbaebc3f` | 通过 |
| emikulic/darkhttpd | `71dd1e983d6b` | gcc 12.2.0 | `darkhttpd` | 5.7 | 0.11 | `8d66d46cb8f7` | 通过 |
| yhirose/cpp-httplib | `543d0527058e` | g++ 12.2.0 | `httplib` | 13.3 | 0.29 | `6c879ee241d7` | 通过 |
| jqlang/jq | `bde101ec37e5` | gcc 12.2.0 | `jq` | 150.8 | 1.21 | `0b3b46927542` | 通过 |
| m3ng9i/ran | `903da51a0ec5` | go 1.26.12 | `.` | 67.5 | 6.60 | `063218daa9a9` | 通过 |
| caddyserver/caddy | `90f8d614a043` | go 1.27.5 | `./cmd/caddy` | 447.8 | 38.41 | `c4b86d25a4d6` | 通过 |
| tsenart/vegeta | `a5dcbf48acd8` | go 1.26.12 | `.` | 89.3 | 9.06 | `af870550c032` | 通过 |
| svenstaro/miniserve | `5a3544d0b4c6` | cargo 1.101.0 | `miniserve` | 346.0 | 17.33 | `376253333411` | 通过 |
| sharkdp/bat | `9546d4e190e3` | cargo 1.101.0 | `bat` | 244.4 | 7.93 | `e9c7cbdcdcc4` | 通过 |
| spring-guides/gs-spring-boot | `38a8f98982d8` | maven 3.10.3 jdk 21.0.13.1 | `complete` | 257.0 | 19.04 | `02cbd7846b55` | 通过 |
| spring-projects/spring-petclinic | `3be767b4d6eb` | maven 3.10.3 jdk 21.0.13.1 | `.` | 498.5 | 57.54 | `ee43afef5213` | 通过 |
| golang/example | `7f05d217867b` | go 1.26.12 | `helloserver` | 50.4 | 4.59 | `27f12ddc275d` | 通过 |

## 交叉核验

- 本地批次的 `report.json`包含完整运行 ID、提交、实际镜像、工具版本、阶段时间、SPK 摘要及回执。
- 另行并发复验使用相同版本的平台和 Worker。两个项目各对相同提交发起两次独立运行，4 次通过且未复用结果。
- macOS 和 systemd 发行包分别核对完整校验清单。两个发行包中的 92 个 Worker 文件、运行清单及服务端 JAR 均与本次运行一致。
- 平台 JAR 的 SHA-256 为 `929a598f006745926464c13e07f198f531d0a29fbf1fee4dbc128d9f3c9ddbca`。工具目录的 SHA-256 为 `74b0d45d9e011cd5279588692cd92e40a9b0e81e54c6625858f9f14bb3ba7e78`。

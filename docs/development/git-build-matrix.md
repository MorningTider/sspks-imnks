# 24 个 Git 仓库的分阶段构建验证

[开发与验证](README.md) · [识别规则](automatic-build.md) · [固定规则核查](project-coupling.md) · [依赖问题处理](../operations/automatic-dependencies.md)

## 结果怎么读

本页保留历史结果。相同提交的后续对照见[新一轮分阶段复验](git-build-recheck.md)。

在同一批公开提交上对比 1.3.0 和 1.4 候选版本。两次扫描均有 23 个仓库找到至少一个候选模板，包含只检测到 Dockerfile 和示例目录的情况。候选模板还需要核对工作目录、产物、入口及 DSM 依赖。

- 24 个仓库都做了隔离构建或语法检查。12 个产生了可以通过平台 SPK 结构检查的文件，3 个只通过局部检查，9 个仍受阻。
- 选定 22 个项目的工作目录与工具做 Worker 依赖准备。按最终一次结果统计，8 个准备完成或无需下载，14 个受阻。其余 2 个直接用自定义命令。编译阶段允许人工补齐已经核对的输入，表中单独标明。
- 所有样本均未在生产平台建项目，未走自动审批、发布或真实 DSM 安装。样本含库、框架、示例、命令行程序和多模块工程，不能据此估算任意项目的一键交付率。

## 固定提交和结果

点击仓库名进入本次测试的准确提交。每行列出全仓库候选模板的并集，实际验证只选其中一个目录和一种构建方式。「结构通过」表示测试包可以被平台解析。Python wheel 没有捆绑完整运行依赖。

| 公开仓库与提交 | 候选模板 | 自动依赖 | 最深验证 | 实际输入和限制 |
| --- | --- | --- | --- | --- |
| [pallets/flask · 49943b5a9](https://github.com/pallets/flask/tree/49943b5a94413a530761350f04e896f76e8d620e) | python | 受阻 | 结构通过 | PyPI 文件站不可达。另备构建后端，仅生成 wheel |
| [pallets/click · fb0a8e1a6](https://github.com/pallets/click/tree/fb0a8e1a6283e5267478120a6cc0a01909fff3b0) | python | 受阻 | 结构通过 | PyPI 文件站不可达。另备构建后端，仅生成 wheel |
| [bottlepy/bottle · 8ce7ae932](https://github.com/bottlepy/bottle/tree/8ce7ae9321d77baa1ea3a032946dfc4eaed0f570) | pip、python | 完成 | 结构通过 | 使用 Worker 准备的依赖和 Python 模板生成 wheel |
| [psf/requests · c184a0aa7](https://github.com/psf/requests/tree/c184a0aa7339f34552864ca8adcd1b9b5191e9ea) | pip、python | 受阻 | 结构通过 | PyPI 不可达。另备构建后端，仅生成 wheel |
| [simonw/datasette · fa8ff0888](https://github.com/simonw/datasette/tree/fa8ff0888421c6a68da33ac223072d0afbbc7462) | buildkit、npm、python | 受阻 | 结构通过 | 运行依赖 setuptools 缺少版本约束。另备构建后端，仅生成 wheel，未验证前端 |
| [http-party/http-server · 0d3b7bb5b](https://github.com/http-party/http-server/tree/0d3b7bb5b6e8a59fd450ae2dca65870009cfcd8b) | buildkit、npm | 受阻 | 受阻 | 锁中有包缺 resolved，缓存不全。需重新生成带来源和强摘要的锁 |
| [vercel/serve · fdb65e3ab](https://github.com/vercel/serve/tree/fdb65e3ab49518711d5f6019e30c0e2f0bb7aebe) | pnpm | 受阻 | 受阻 | 已提示 compile 候选，解析 689 条记录。npm 站不可达，基础镜像也缺 pnpm 10.33.0 |
| [markedjs/marked · 3ce271c10](https://github.com/markedjs/marked/tree/3ce271c1048aa788e3c7225f9e523c9932e7db89) | npm | 受阻 | 受阻 | 锁中有非公共 npm 下载地址，须核验后另备归档。断网缓存也有缺项 |
| [expressjs/express · 2b4068713](https://github.com/expressjs/express/tree/2b40687138943154feb41dbf378b3c795db54c72) | 无 | 受阻 | 受阻 | 选定目录缺 npm 锁，npm ci 无法执行 |
| [louislam/uptime-kuma · 45eaf9d33](https://github.com/louislam/uptime-kuma/tree/45eaf9d33836029ea6376b68468a2e744824db23) | buildkit、npm | 受阻 | 受阻 | 依赖站不可达，断网缓存缺项。试用的 Node 22 也低于项目要求的 26.2.0 |
| [erusev/parsedown · 4e433a8d5](https://github.com/erusev/parsedown/tree/4e433a8d57078645b55d21fd12c887d3ba6ca01e) | composer | 完成 | 局部检查 | 用 php -l 检查 PHP 文件，未验证作为依赖集成 |
| [slimphp/Slim · ac00f5b24](https://github.com/slimphp/Slim/tree/ac00f5b242be32668e39e11c72cf301b97bec331) | composer | 受阻 | 局部检查 | 缺 composer.lock，仅完成 PHP 语法检查 |
| [DaveGamble/cJSON · 6d9f2443a](https://github.com/DaveGamble/cJSON/tree/6d9f2443ab071f86e5d9b43025a40929ec41c46c) | cmake | 完成 | 结构通过 | 手写 GCC 命令生成共享库，未走完整 CMake 安装 |
| [emikulic/darkhttpd · 71dd1e983](https://github.com/emikulic/darkhttpd/tree/71dd1e983d6b18b0d4cd6f80d07b7bb1e24c5df1) | buildkit | 未运行 | 结构通过 | 直接用 GCC 构建可执行文件，未走 Dockerfile |
| [yhirose/cpp-httplib · f8f21db58](https://github.com/yhirose/cpp-httplib/tree/f8f21db582437cd7658a327856bdffe0903c88ea) | buildkit、cmake | 完成 | 局部检查 | 用最小 C++ 程序包含头文件并编译链接 |
| [jqlang/jq · 84882169b](https://github.com/jqlang/jq/tree/84882169b9b420547e3b2a28aa7c68570984d4b6) | buildkit | 未运行 | 结构通过 | 缺 1 个子模块。按固定提交补齐后静态编译并检查正则表达式 |
| [m3ng9i/ran · 903da51a0](https://github.com/m3ng9i/ran/tree/903da51a0ec54f4827c085a8971bc91fddb0336a) | buildkit、go | 完成 | 结构通过 | 重试后模块齐备，Go 断网编译 |
| [caddyserver/caddy · 4c0e85564](https://github.com/caddyserver/caddy/tree/4c0e855641b1dfec534fbeb598c303a220b3a25f) | go | 受阻 | 受阻 | Go 代理不可达，缺离线模块，编译目标 cmd/caddy |
| [tsenart/vegeta · a5dcbf48a](https://github.com/tsenart/vegeta/tree/a5dcbf48acd83383d3687c3634ce067a54b06983) | buildkit、go | 受阻 | 受阻 | Go 代理不可达，缺离线模块 |
| [svenstaro/miniserve · 5a3544d0b](https://github.com/svenstaro/miniserve/tree/5a3544d0b4c6d69ba0c41254a555517aff96ebbb) | buildkit、cargo | 完成 | 结构通过 | 重试后用 vendor 缓存离线编译调试版二进制 |
| [sharkdp/bat · 8e3bc87e6](https://github.com/sharkdp/bat/tree/8e3bc87e67a7b4f84b3e23a3a1e7de32dd0ab274) | buildkit、cargo、cmake、dotnet、go、pip | 完成 | 结构通过 | 扫描到 94 个子模块引用。用 vendor 缓存离线编译根目录调试版，未验证全部子模块 |
| [spring-guides/gs-spring-boot · 38a8f9898](https://github.com/spring-guides/gs-spring-boot/tree/38a8f98982d8055279709e1db1278d48be562412) | gradle、maven | 受阻 | 受阻 | 选 complete 中的 Maven，仓库不可达，缺父 POM |
| [spring-projects/spring-petclinic · 3be767b4d](https://github.com/spring-projects/spring-petclinic/tree/3be767b4d6ebde5e331302c546d31a3e6884737c) | buildkit、gradle、maven | 受阻 | 受阻 | 选根目录 Maven，仓库不可达，缺父 POM |
| [golang/example · 7f05d2178](https://github.com/golang/example/tree/7f05d217867b2af52b0a28c6d1c91df97e1b5b39) | go | 完成 | 结构通过 | 只构建 helloserver 子目录，无外部模块 |

## 复核步骤与局限

1. 取上表提交，在本地 Git 对象库调用 HttpsGitVersionLookup.inspectCommit 和 UpstreamAnalysisServiceImpl.buildLocations。两个版本读取同一提交，核对工作目录、声明证据和候选命令。24 个仓库均未触发子目录扫描截断。子模块只计数，不拉取地址。
2. 由测试人员选定目录和工具，调用 Worker 的 stage_auto_dependencies。联网只准备依赖。网络错误按重试策略复测，未对证书、来源、摘要或缺锁错误降级。测试直接指定 Python 与 Maven 版本参数，未验证线上工具目录或每个项目的预设匹配。
3. 对固定提交执行 git archive。将源码送入 linux/amd64 容器，关闭网络，用非特权用户、只读根文件系统和临时输出目录执行 [Worker 构建入口](../../worker/build-application.sh)。基础镜像与自定义编译命令由测试人员选择。部分示例使用 Python 3.12、Node 22、Go 1.26、Rust 1、JDK 21。对准备完成的 Go 和 Rust 缓存分别启用本地模块代理和 vendor 目录。编译结果只取普通文件。
4. 对有产物的样本用 [SPK 封装入口](../../worker/package-spk.py) 生成合成元数据的测试包。启停脚本固定返回失败，防止作为可用服务启动。用 [SpkInspector.inspectForStorage](../../server/src/main/java/com/morningtider/spk/artifact/support/SpkInspector.java) 逐包确认测试标识。jq 的 vendor/oniguruma 使用主仓库 gitlink 锁定的 [4ef89209a](https://github.com/kkos/oniguruma/tree/4ef89209a239c1aea328cf13c05a2807e5c146d1) 归档，手工合并后编译。归档缺 Git 版本信息，版本字符串不完整。
5. 通用安装、重启、升级和恢复另用[隔离验收测试](../verification/automatic-acceptance.md)验证。样本的正式服务入口、依赖分发许可、升级迁移和真实设备兼容性需逐项验收。不得将这批结构检查结果作为发布证据。

## 已转成自动回归的情况

- 固定提交里有子模块时提示缺失内容及处理方式。遇到 pnpm 分行摘要可继续解析，重复字段和额外来源仍阻断。缺少 npm 来源或摘要时给出具体字段名。
- 工作区成员、目录声明和包管理器变化在新修订复核时单独检查。候选脚本只供确认。日志区分依赖站不可达、来源不受支持、锁不完整和离线缓存缺项。
- 在仓库根目录运行 `bash tools/check.sh`。常规测试使用本地固定样本和合成数据，不会重新下载上表的外部仓库。真实联网复测应单独记录提交、容器镜像、依赖条件和人工输入。

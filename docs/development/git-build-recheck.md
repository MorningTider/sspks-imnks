# 同一批 24 个 Git 仓库的交付复验

[开发与验证](README.md) · [从空目录自动复验](git-cold-delivery.md) · [原始提交表与历史结果](git-build-matrix.md) · [交付指标](continuous-delivery.md)

本轮基线为 `3af16d9`，使用开发工作树以及历史表中的固定提交和 jq 子模块。前一轮在 `a338e6e` 的开发工作树上识别到 23 个仓库的构建候选，完成 18 个隔离测试包和 6 个服务重启检查。本轮 24 个仓库均有构建候选，24 个测试包通过结构检查，并从每个包提取产物执行对应的功能检查。

## 结果范围

| 验证目标 | 序号 | 结果 |
| --- | --- | --- |
| 服务或服务示例 | 5、6、7、10、14、17、18、20、22、23、24 | 11 个服务分别启动两次，回环 HTTP 请求和响应内容通过 |
| 库、框架、头文件 | 1、2、3、4、8、9、11、12、13、15 | 10 个通过实际调用。Express 和 cpp-httplib 使用临时测试路由，不重复计为独立服务 |
| 命令行 | 16、19、21 | 3 个通过数据处理断言 |

测试从本地 Git 对象归档源码。在宿主准备依赖时使用授权来源或复核过的固定缓存。容器按 linux/amd64 运行，没有外网和宿主 Docker 接口，使用非特权用户、只读根目录和临时可写区。构建脚本及包内程序都在容器中执行。测试套件使用专用标识和拒绝启动的 DSM 钩子，只验证包体。未安装到群晖、未演练 DSM 升级、未发布。

本次固定了提交、目标目录、编译环境、测试包元数据和业务断言。部分 C/C++、Go 和 Rust 项目使用选择好的编译命令，jq 另行提供固定子模块。多入口仓库只验证下表中的目标。既有镜像和依赖缓存降低了下载需求。这些数据不能计算任意仓库首次接入或无人交付的成功率。

## 上次没有完成组包的六项

| 序号 | 仓库 | 原因和本轮处理 | 包内验证 |
| --- | --- | --- | --- |
| 6 | http-party/http-server | npm 锁缺下载地址或只有 SHA-1，另有生产依赖被标为开发依赖。按固定版本核对公开源的强摘要并沿生产依赖图保留 48 项 | HTTP 返回测试文件，重启后再次验证 |
| 7 | vercel/serve | 元数据体积超限且镜像缺 pnpm。核对 pnpm 10.33.0 的 SHA-512，限制分段解析范围并验证 629 个固定包，生产安装保留 66 项 | 运行包内 build/main.js，两次 HTTP 200 |
| 8 | markedjs/marked | npm 锁有一个非标准 GitHub 归档链接。复查该提交的可下载条目均具备摘要。对支持的固定引用通过批准的归档源核对强摘要，验证 507 个依赖文件，收集 lib | 用包内模块把 Markdown 转为指定 HTML |
| 9 | expressjs/express | 没有 npm 锁，原流程既未识别模板也无法离线安装。按静态发布清单解析生产依赖，生成 67 项临时锁，禁用安装脚本 | 只调用包内框架，临时路由两次 HTTP 200 |
| 12 | slimphp/Slim | 缺少 composer.lock，镜像没有 Composer。核验 Composer 工具，按 PHP 版本解析 7 个正式依赖，校验 Git 文件树，容器离线求解并安装 | 通过自动加载创建应用，检查路由命中、路径参数与未命中 |
| 23 | spring-projects/spring-petclinic | 传递依赖采用 `[1.81,1.82)`。核对闭合的下界版本 1.81，双源核验并生成本地索引，修正继承和插件版本识别 | H2 模式两次核对宠物、主人及兽医数据。84 项上游测试通过 80 项，无 Docker 接口跳过 4 项数据库集成测试，未执行在线 SBOM 目标 |

## 其余十八项

| 序号 | 仓库 | 从本轮包取得的证据 |
| --- | --- | --- |
| 1 | pallets/flask | 干净环境离线安装后，测试客户端访问自定义路由并核对响应内容 |
| 2 | pallets/click | 调用命令，核对成功退出和输出文本 |
| 3 | bottlepy/bottle | 匹配 GET 路由并调用处理方法 |
| 4 | psf/requests | 核对构造的请求方法、路径和参数，无外部请求 |
| 5 | simonw/datasette | 原来解析无版本限制的依赖受阻，跳过依赖构建又漏掉 pluggy。自动准备 34 个 wheel 输入，包内 32 个 wheel 离线安装和 pip check 通过。两次启动均核对首页和 /-/versions.json，版本 1.0a49 |
| 10 | louislam/uptime-kuma | 原来仅打包前端。利用镜像同版本 Node 头文件编译原生模块，补上后端、生产依赖、数据库模板和 SQL 迁移。空目录初始化 SQLite 后，重启复用同一数据目录，两次检查首页、数据库状态和库文件 |
| 11 | erusev/parsedown | 使用自动生成的 PHP 库步骤，核对 mbstring、自动加载和 Markdown 渲染 |
| 13 | DaveGamble/cJSON | GCC 编译并运行 C 测试，加载包内动态库解析 JSON |
| 14 | emikulic/darkhttpd | GCC 编译，静态文件和重启检查 |
| 15 | yhirose/cpp-httplib | 从包中取出头文件，用 C++17 编译临时服务，两次 HTTP 200 |
| 16 | jqlang/jq | 固定子模块编译，执行包内二进制核对正则结果 |
| 17 | m3ng9i/ran | 离线 Go 构建，静态文件和重启检查 |
| 18 | caddyserver/caddy | 复用核验过的依赖，编译 cmd/caddy。静态文件和重启检查通过，未注入官方发行版本信息 |
| 19 | tsenart/vegeta | 检查版本，输入合成记录后核对报告中的请求数、成功率、状态码。无压力请求 |
| 20 | svenstaro/miniserve | Cargo 离线调试构建，静态文件和重启检查 |
| 21 | sharkdp/bat | Cargo 离线调试构建，核对文件输出 |
| 22 | spring-guides/gs-spring-boot | 选择 complete。离线 Maven 两项测试通过，从包内 JAR 两次核对问候文本 |
| 24 | golang/example | 只选 helloserver 示例，重启前后核对响应 |

## 复核方法

1. 每轮使用独立目录。按[历史表](git-build-matrix.md)的顺序，在 `pins.txt` 中写入 24 行仓库路径和 40 位提交，每行用一个空格分隔。每个本地 Git 库放在 `repos/组织-仓库`。测试包命名为 `sample序号.spk`，套件标识为 `matrix序号`。从固定提交生成新的包，禁止混入上一轮的包。
2. 在 server 目录设置 `SPK_VERIFICATION_MATRIX` 为上述目录的绝对路径，设置 `SPK_VERIFICATION_MATRIX_STRICT=1` 并运行 `mvn -Dtest=FixedRepositoryMatrixTest test`。检查使用实际服务端识别和 `SpkInspector.inspectForStorage`，拒绝重复仓库、空候选、缺包和错误套件标识。省略严格模式可记录部分失败时的结果。输出为 `inspection.json`。
3. 上述检查只读 Git 和包结构。另在断网容器中解包执行表中的功能检查，记录输入提交、包摘要、测试条件和退出结果。库使用测试调用，服务必须核对真实响应并重启。静态校验不计作运行验证，未覆盖项应单独列出。
4. 已有流水线需核对[接入候选](onboarding-review.md)和[依赖准备](../operations/automatic-dependencies.md)。新模式只处理能从声明安全确定的输入。未授权来源、摘要冲突、入口不唯一或不确定的外部副作用仍然阻止自动继续。

# 在断网构建前准备项目依赖

[手册首页](../README.md) · [部署与运维](README.md)

在应用构建步骤选择自动工具链，确认目标架构、镜像摘要和工具版本后保存修订。Worker 在该步骤的工作目录读取固定提交里的锁文件。准备完成后，构建容器从只读的 `/dependency-cache` 消费依赖。已有固定依赖归档和手工镜像继续使用原流程。自动工具链与固定归档不能在同一步叠加。

本页面向应用编译所需的依赖。要查 DSM 安装套件时缺少的运行时，请看[发布前套件依赖分析](../platform/dependency-availability.md)。

## 支持范围

大批量 Node 依赖分批处理，每批最多四个并行下载。同一内容不并发落盘，剩余额度或可用磁盘不足时退回串行，完整性失败后不启动下一批。npm 与 pnpm 原生扩展可复用工具镜像中的 Node 头文件，要求主、次、补丁号全部匹配并且没有显式指定目录。

Maven 在固定版本、双来源校验下解析父级 BOM 的属性覆盖、插件独立依赖和 Surefire 3 的 JUnit Platform 提供程序。父级默认属性与子项目最终版本可能不同。项目使用扩展、多模块或运行时动态下载时，仍需适用的固定离线依赖。

同一行列出多个文件时从左到右选取第一个存在的文件。若该文件格式错误或校验不通过，任务停止。请提交修正后的锁文件，或切换到已验证的离线归档。

| 步骤 | 工作目录中的输入 | 准备结果和约束 |
| --- | --- | --- |
| npm | `npm-shrinkwrap.json`、`package-lock.json` | v2 或 v3。npm 压缩包必须声明 HTTPS 地址和 SHA-256、384 或 512 的 SRI 摘要。按 npm 内容缓存布局写入，执行 `npm ci --offline`。 |
| pnpm | `pnpm-lock.yaml` | 锁文件格式 6.0、9.0 的标准 `packages` 映射。6.0 支持带精确版本的同级依赖组合，每种组合都要提供相同的文件摘要。读取分开声明工具和应用的多段锁文件，跳过明确不支持目标 Linux 架构的包，同一坐标出现矛盾的摘要或平台声明会停止。要求固定版本和 `resolution: {integrity: …}`。支持格式化工具换行的花括号写法和只含一个 integrity 的缩进块，拒绝重复声明及额外下载地址。核对公开版本的摘要和发布时间。容器内用本机回环只提供选中的版本、时间及压缩包，保留冻结安装和发布时间检查。自定义 tarball、Git 引用和特殊 YAML 写法需用归档。 |
| Yarn | `yarn.lock` | 支持 Classic v1 和强 SRI 摘要。Yarn 公共域名的同路径文件从 npm 获取，写入离线镜像。Berry 需用归档，私有地址见[依赖源协议](dependency-sources.md#来源协议)。 |
| Python | `uv.lock`、`requirements.lock`、`requirements.txt`、`pyproject.toml` | 优先采用 uv v1 或带 SHA-256 的精确需求。存在 `pyproject.toml` 时另行读取构建声明，容器内通过 pip 离线安装构建后端。没有锁文件时可解析静态运行时依赖。 |
| pip | `requirements.lock`、`requirements.txt`、`uv.lock` | 同样校验 wheel。默认构建命令读取 requirements 文件。只有 uv 锁文件的项目请用 Python 模板。动态范围、环境标记、源码包和 VCS 依赖需转成目标平台的精确需求或用归档。 |
| Maven | `.mvn/dependencies.sha256`、`maven-lock.sha256`、`pom.xml` | 按下节说明准备本地仓库及默认生命周期插件。容器使用 `mvn --offline package`。 |
| Gradle | `gradle/verification-metadata.xml`、`gradle/dependencies.sha256`、`gradle.lockfile`、`build.gradle` 或 `build.gradle.kts` | 优先使用各制品的 SHA-256。普通锁文件应列出完整坐标，按 POM 和 JAR 解析。在容器内为插件、项目和构建脚本注册本地 Maven 仓库，使用镜像内的 Gradle 执行 `--offline`。 |
| Go | `go.sum` | 通过本地文件代理提供固定模块、版本信息及 `.mod`。按规范文件名和解压内容复算 h1。若仅有不含 require 或 replace 的 `go.mod`，不下载模块。模块代理重定向和缺失校验的文件需要归档。 |
| Cargo | `Cargo.lock` | v3 或 v4，仅支持有 SHA-256 的 crates.io 归档和项目本地包。安全展开为 vendor 目录，生成 `.cargo-checksum.json`，离线替代 crates.io。Git 依赖和私有仓库需用归档。 |
| .NET | `packages.lock.json` 或独立的 `.csproj` | 从 NuGet 官方目录核对包名、版本、文件大小和整包 SHA-512。签名包的整包摘要可能与锁定的 `contentHash` 不同，这时在隔离容器用 .NET SDK 6 及以上自带的 NuGet 读取器校验内容，再执行锁定还原。没有锁时仅接受单个未声明依赖、工程引用或外部导入的项目，使用本地空源还原。 |
| Composer | `composer.lock` 或无包依赖的 `composer.json` | 模板使用 `--no-dev --no-plugins --no-scripts`。正式依赖需锁定同一 GitHub 提交的源代码与发行 ZIP。核对提交、归档注释和每个文件的 Git 对象编号后，在容器的临时工作副本中将发行路径指向本地只读镜像。私有包、不支持的归档与 GitHub 限额不足时需改用离线归档。 |
| CMake | `CMakeLists.txt` | 支持无下载项目，以及 `FetchContent_Declare(name URL https://github.com/owner/repo/archive/v1.zip URL_HASH SHA256=...)` 的静态声明。Worker 使用固定的 GitHub 下载主机复核 ZIP，模板配置时将源码目录指向只读挂载。动态脚本、ExternalProject 和未提供摘要时需提供预置依赖。 |

处理 pyproject、uv 和 Cargo 的 TOML 文件需要 Worker 的 Python 3.11 或更新版本。新模板的镜像和工具版本选择见[可信工具目录](../development/automatic-build.md#实际使用)。

## Python 项目怎样准备构建后端

平台在固定提交的每个工作目录分别分析依赖。若同目录同时存在 `requirements.lock` 和 `requirements.txt`，按锁文件列出依赖名称，忽略旧的文本清单。锁文件超过分析上限时提示核对，不使用文本清单代替。Worker 会检查实际版本和摘要，锁定不完整时停止。Python 模板另有 `uv.lock` 时优先使用 uv 锁，`pyproject.toml` 仍用于核对项目声明与构建后端。

Worker 使用本机的 [packaging](https://packaging.pypa.io/en/stable/requirements.html) 解析依赖表达式和目标环境标记。也兼容 pip 自带的 packaging。目标 Python 至少要锁定到次版本。以下项目可以在没有预装 setuptools 的 Python 镜像里构建。

```toml
[build-system]
requires = ["setuptools>=70.1,<81"]
build-backend = "setuptools.build_meta"

[project]
name = "demo-app"
version = "1.0.0"
requires-python = ">=3.11"
dependencies = ["packaging>=24,<26"]
```

1. 先检查 `requires-python`，读取 `build-system.requires`。省略构建系统声明时沿用 [pip 的默认构建后端](https://pip.pypa.io/en/latest/reference/build-system/)。旧版 setuptools 可能在构建时请求 wheel，Worker 会预先准备。
2. 已存在锁文件时，直接运行依赖必须能在锁中找到满足条件的版本。没有锁文件时，`project.dependencies` 的每项需指定版本或范围。构建工具和传递依赖可只给包名。Worker 用 [PyPI 官方 JSON](https://docs.pypi.org/api/json/) 核对名称、版本、Python 要求和 SHA-256，按约束从新到旧筛选支持目标 Linux 架构的稳定 wheel，跳过已撤回版本。接受 `Requires-Dist` 和可静态判断的环境标记。每次解析最多处理 256 个包、4096 个依赖表达式。
3. 容器执行 `pip wheel --no-index`，只从已验证的本地 wheel 目录安装构建后端。后端位于 pip 的临时隔离环境，应用产物目录只包含应用及所需的运行时 wheel。Worker 宿主机不执行项目脚本和构建后端。
4. 步骤日志记录项目声明及 wheel 清单摘要。范围约束可能随 PyPI 发布新版本而选择不同文件，严格复现请固定包含构建依赖的锁文件或使用离线归档。遇到版本冲突不会自动降级或改锁。直接 URL、动态依赖、项目内自定义后端路径、仅有源码包、内核专属条件和构建时临时发现的额外依赖可能无法通过，请提供完整归档。

## Maven 和 Gradle 的校验边界

首选在项目中提交 SHA-256 清单，覆盖构建所需的 POM、JAR、插件、父 POM、BOM 和其他元数据。每行写小写摘要、空格和 Maven Central 仓库内的相对路径，空行或以 `#` 开头的行会跳过。可从已审核的精简仓库目录生成清单。

```sh
find . -type f \( -name '*.jar' -o -name '*.pom' -o -name '*.module' -o -name '*.aar' \) \
  | sed 's|^\./||' | LC_ALL=C sort | xargs sha256sum > /tmp/dependencies.sha256
```

仅在确认仓库内全是公开标准坐标、文件路径不含空格和特殊字符后使用上述命令。提交前复核清单，尤其注意插件及内部组件是否允许向公共仓库查询。

只有普通 POM 或 Gradle 坐标锁时，Worker 要求固定发布版本。先从 [Google 的 Maven Central 镜像](https://docs.cloud.google.com/docs/buildpacks/java?hl=zh-CN)读取同路径文件并计算 SHA-256，再核对 Central 文件或本地缓存。任一来源缺失、重定向或两份内容不同都会停止。两端可能有同步延迟。两份一致只能证明读取时的内容一致，无法提供项目提前锁定的摘要或发布者签名。生成的 `.sspks-central.sha256` 随本次临时挂载一起清除，步骤日志保存清单摘要。

- Maven 支持单模块静态项目，解析父 POM、属性、[依赖管理与导入 BOM](https://maven.apache.org/guides/introduction/introduction-to-dependency-mechanism.html)、常见传递依赖和显式插件。默认插件版本来自工具链锁对应 Maven 3 的 [default-bindings.xml](https://maven.apache.org/ref/3.9.9/maven-core/default-bindings.html)。不在宿主机执行 Maven、Wrapper、扩展和项目代码。
- 多模块、构建扩展、动态版本和快照版本应使用完整清单或归档。静态解析无法覆盖任意 Maven Profile、插件运行时才决定的依赖、所有冲突仲裁规则或 Gradle 插件门户。构建阶段缺包会直接报错，不能自动放开网络。
- 无锁的 Gradle 仅支持简单单项目。可以声明 `plugins { java }` 或 `plugins { id 'java' }` 等内置插件、空依赖块、`mavenCentral()`、字面量名称与版本。外部插件、非空依赖、`buildSrc`、多模块和动态脚本需先提交锁或校验清单。该检查只读文本，不在宿主机执行 Gradle。
- Gradle 校验元数据应包含实际会使用的 POM 和模块描述。标准 `gradle.lockfile` 仅覆盖已列出的坐标。依赖仓库重写、插件标记、额外变体或分类制品等复杂工程建议提供完整校验元数据或离线归档。

## 下载、缓存与失败处理

- 宿主机仅从 Git 固定树读取普通文件。默认来源限于 `registry.npmjs.org`、`files.pythonhosted.org`、`pypi.org`、`repo.maven.apache.org`、`maven-central.storage-download.googleapis.com`、`proxy.golang.org` 和 `static.crates.io` 的固定 HTTPS 路径。NuGet 使用 `api.nuget.org`。Composer PHAR 使用 `getcomposer.org`。公开 GitHub 发行物限于 `api.github.com` 的固定提交文件树和 `codeload.github.com` 的 ZIP 路径。不跟随跳转，不读取项目提供的代理、凭证或自定义仓库配置。可在「网络与下载 → 依赖源」[按生态设置可信镜像、代理和故障切换](dependency-sources.md)。相关包名、版本和文件路径会发送至所选仓库。含私有坐标的项目应只配置可信内网出口，或使用离线归档。
- 默认直连。管理员可在 Worker 进程环境设置 `SPK_TOOLCHAIN_HTTPS_PROXY=http://proxy.example:7890`。仅允许无认证的 HTTP CONNECT 代理，不得附带用户信息、路径或查询参数。隧道目标固定为已准入的 HTTPS 仓库及其授权端口，默认 443，Worker 仍校验原站证书。该地址不会传入构建容器。连接仅在当前依赖准备步骤内复用。
- 项目缓存键包含项目范围、目标架构、工具、依赖源策略和内容摘要。缺少项目范围时按固定源码树隔离。命中后仍会复核摘要。元数据及双源核验可能仍需 HTTPS 请求。镜像和包管理器自身的固定制品独立处理。
- Worker 私有缓存位于工作状态目录下的 `auto-dependencies`。按最近命中时间裁剪至 2 GiB、最多 60000 个文件。单个锁文件或元数据响应最多 12 MiB，npm 元数据解压后单份最多 32 MiB，累计最多 4 GiB，单个制品最多 128 MiB。单次准备最多 4096 个依赖文件，预算 1 GiB，计入镜像核对数据、元数据和解压内容。任务还受磁盘预留空间、步骤时限和租约取消约束。
- 未完成的依赖目录不会挂载。临时连接故障、响应中断及 HTTP 408、429、500、502、503、504 最多再试两次，依次等待 1 秒和 2 秒。证书、摘要、锁格式和来源错误直接停止。隔离重放禁止自动准备工具或下载依赖。管理员可在 Worker 上用 `SPK_TOOLCHAIN_PUBLIC_ENABLED=false` 停用公开工具链解析。

## 手工镜像后续扩展

当前手工预设镜像继续使用手工离线缓存或固定归档。后续若让手工镜像单独选择自动依赖，应在步骤上独立声明依赖工具，保持原镜像摘要、架构、审批与预拉取流程。先在断网容器内按固定命令复核工具版本，再复用同一依赖准备和挂载流程。缺少准确版本时，Maven 生命周期插件或 Python ABI 无法可靠推断，只宜接受完整校验清单。BuildKit、重放和已绑定归档的步骤继续禁用此模式。

## 从构建日志定位依赖问题

- **依赖锁不完整**。先确认工作目录。npm 报 `omits resolved` 或 `omits integrity` 时，让包管理器重新生成带下载地址和强摘要的锁文件。平台不会按包名猜地址。
- **依赖来源不支持**。锁文件引用额外的 Git 或自定义下载站时，按项目核验来源并准备离线归档。使用固定归档的步骤需切换到相应的手工镜像配置。
- **依赖源连接失败**。检查运行任务的 Worker 到具体依赖站点的出口。工具目录能选到编译镜像也可能遇到这类错误。
- **离线依赖不完整**。检查依赖准备日志和缓存挂载。Go 需要对应版本的模块和摘要，Maven 还需父 POM 和插件。保留编译容器的断网设置。

## 本地复核

在 `worker/` 使用 Python 3.12 运行 `python3 -B -m unittest tests.test_auto_dependencies`。测试使用临时 Git 树和合成仓库数据。存在 npm 时会实际执行离线安装。存在 pip 时用测试生成的自定义后端验证构建隔离与离线产物。设置 `SSPKS_TEST_PNPM` 或 `SSPKS_TEST_GRADLE` 为已安装程序的绝对路径，可以额外验证 pnpm 回环安装和 Gradle 离线依赖解析。两项测试需要本机套接字权限，不访问真实包仓库或 NAS。pnpm 测试使用独立的临时 HOME，请将变量指向本地可直接运行的 pnpm 程序。需要联网查找发行版的 Corepack 启动器会在离线测试中失败。

# Git 来源、发行版与附件

「上游资源 → Git 项目配置 → 来源协议与附件能力」列出可用来源、当前协议和能查询的内容。部署方决定允许平台访问哪些主机，平台管理员决定这些主机使用哪种发行 API。项目配置只保存仓库、版本来源、筛选条件与凭证引用。多个项目可以共用同一站点，各自选择标签前缀、分支和附件规则。

## 接入一个新仓库

1. 在「来源协议与附件能力」确认站点。首次接入自托管服务时，管理员选择 GitLab、Gitee、Forgejo 或通用 Git，点击「保存协议」。保存影响该来源的所有公开发行查询，平台会让旧检测结果失效。已经开始的运行继续使用自己的快照，下载前仍会核对站点授权。
2. 在「接入 Git 项目」填写 HTTPS 仓库地址。自动识别依次查找正式发行、稳定标签和远端默认分支。通用 Git 从稳定标签开始。没有可用候选时可手动指定分支或标签。只有能查询发行附件的公开项目可以选择「获取 Release 成品 SPK」。
3. 用「预览当前配置」核对来源、引用、提交和附件。首次接入可先只检测，确认后再配置打包、自动验收与发布条件。修改过协议的项目需要重新检测，若切换为通用 Git，还应删除原有预发布或附件筛选条件。
4. 通过「上游资源 → 资源库」保存固定标签的 Release 成品或[自动跟踪正式版 SPK](usage.md#自动跟踪正式版-spk)，或在流水线资源节点选择「项目 Release」「指定仓库 Release」。项目模式使用本次运行的快照，指定仓库模式按输入标签重新核验。各流水线默认固定所选修订，跟随更新需在节点中单独开启。

| 来源 | 识别与授权 | 发行和附件 |
| --- | --- | --- |
| GitHub | 公开 github.com 沿用 GitHub API 和原有凭证策略 | 使用正式 Release 或标签。已有 GitHub 资源下载和重试策略保持不变 |
| GitLab | 已授权的 gitlab.com 默认使用 GitLab。自托管站点可手选。支持子组 | API v4 按完整项目路径读取发行和 links。若发行声明提交，必须与 Git 标签指向的提交相同 |
| Gitee | 已授权的 gitee.com 默认使用 Gitee | API v5 按组织和仓库读取发行及附件 |
| Forgejo | 已授权的 codeberg.org 默认使用 Forgejo。自托管站点可手选 | API v1 按组织和仓库读取发行及附件 |
| 通用 Git | 其他已授权站点的默认值，也适用于选择 HTTPS Git 凭证的项目 | Release 按最高稳定标签处理，候选来源显示 TAG。无原生附件、预发布筛选或成品取件能力 |

GitLab、Gitee、Forgejo 的发行 API 位于主机根路径。若服务部署在子路径、只提供私有 API 或使用不同的 API 结构，请选择通用 Git，使用源码路径。GitHub 官方源码归档、GitHub 专用脚本下载声明仍按原协议工作，其他站点可用公开发行资源节点或已校验的归档。

## 选择仓库、分支和套件版本

- 通用 Git 可以使用单层仓库地址，例如 `https://git.example/demo.git`。主机和端口仍需部署授权。原生发行协议要求组织和仓库名，GitLab 还可以包含子组。
- 没有可用发行或稳定标签时，GitHub 从仓库 API 读取 `default_branch`，其他来源从 `git ls-remote --symref` 读取远端 `HEAD` 的分支名和提交。预览返回实际分支，例如 `dev/trunk`。平台将项目保存为指定分支，远端改默认分支不会让已有项目自动换线。旧服务未给出分支名时，仅尝试表单中填写的备用分支。未填写或分支不匹配时不会创建项目。连接失败或无权访问时先排查授权与网络。
- `v1.2.3+build.5` 可以作为完整引用。比较版本数字时忽略构建元数据，从标签生成 DSM 版本时得到 `1.2.3`。如果两个标签只在 `+` 后不同，本身不会增加套件版本，发布时要确认套件修订号。提取发行说明和查询提交时仍使用完整标签。

## 授权和凭证

来源未列出时，在部署环境的 `SPK_GIT_ALLOWED_ORIGINS` 加入可信 HTTPS 来源，保留已有项，重启平台后刷新来源。写主机和非默认端口，不写账号、路径或查询参数。下例对应一个 GitLab 自托管站点和两个公开站点，请按实际授权取舍。

```sh
export SPK_GIT_ALLOWED_ORIGINS=https://github.com,https://git.example.org:9443,https://gitee.com,https://codeberg.org
```

GitLab、Gitee、Forgejo 只匿名查询公开发行，沿用平台的 Git 网络出口和 JVM 信任的证书。Git 引用查询由平台的 `/usr/bin/git` 执行。绑定 Git 凭证后，凭证只用于对应来源的 Git 操作，公开发行 API 不接收它。GitHub API 凭证也不能绑定到其他站点。内部证书和代理细节见[Git 来源、证书和密钥](configuration.md#git-来源证书和密钥)。

## 版本选择与校验

```mermaid
sequenceDiagram
    participant UI as 管理端或定时任务
    participant P as 项目服务
    participant C as 已授权的来源目录
    participant F as 公开发行 API
    participant G as HTTPS Git
    UI->>P: 项目、版本来源和筛选条件
    P->>C: 核对 HTTPS 来源、协议和修订
    alt 公开站点且请求 Release
        P->>F: 读取同源发行列表
        F-->>P: 标签、附件元数据、可选提交
    else 通用 Git 或 Git 凭证
        P->>G: 读取分支或标签
        G-->>P: 匹配的引用
    end
    P->>G: 解析到固定提交
    opt 受支持的同仓附件
        P->>F: 核验摘要声明和大小
    end
    P->>C: 检测落库前重新核对修订
    P-->>UI: 实际来源、引用、提交和附件
```

上图描述非 GitHub 路径。指定分支和标签按完整引用精确查询，注解标签解析到提交。自动检测稳定标签先去除用户设置的前缀，再按版本数字段比较，例如 v1.2.10 高于 v1.2.9。通用 Git 最多读取 2 MiB 标签，原生发行目录每页请求 50 条，最多 20 页。达到上限仍有更多内容时停止，避免把不完整列表当成最新结果。网络或权限错误会报告失败，只有查询成功且确实无候选时才按回退策略继续。

非 GitHub 附件需要固定仓库内、无查询参数、无跳转的 HTTPS 地址。支持同一发行标签的下载路径和 GitLab 项目内的上传或通用包路径。GitLab 同时返回原始链接和发行下载链接时，优先保留符合要求的原始链接。原始链接是任务产物页面或无法解析时，再按同一规则核对 direct_asset_url。每个附件只选择一个地址，摘要文件也按此顺序选择。外站链接、带临时参数的链接和其他仓库的链接不会进入候选。平台使用发行声明中的 SHA-256 或对应的同名 `.sha256` 文件，校验文件可仅含摘要，也可在摘要后写空格与对应文件名。缺少摘要、缺少有效长度或大于 1 GiB 时仅供查看。下载完成后再比对实际字节数和 SHA-256，任一不一致即停止。

## 从本次运行生成更新日志

在「流水线编排 → 生成 SPK」选择[更新日志生成方式](../platform/publishing.md#群晖更新日志)。平台按本次运行快照中的仓库和提交 SHA 读取标题，不跟随分支最新提交。

选择「使用本次提交标题（含私有仓库）」（`COMMIT`）后，平台跳过 Release 查询，直接读取锁定提交的信息首行。可使用项目为该仓库绑定的 Git 凭证。**标题会随 SPK 公开，且不会发送给 AI。** 如果无法读取标题，平台使用套件名称和实际打包版本。

「自动提取公开发行说明或提交标题」（`UPSTREAM`）与两种 AI 模式（`AI`、`AI_CUSTOM`）按以下顺序处理公开的 GitHub、GitLab、Gitee 和 Forgejo 仓库。

1. 标签构建优先读取对应 Release 的公开正文。GitLab 使用 `description`，Gitee 和 Forgejo 使用 `body`。这三个来源沿用匿名查询并复核标签仍指向本次提交。平台无需下载发行附件。
2. 分支构建直接尝试读取本次提交标题。标签构建在正文缺失、标签漂移或发行查询失败时也尝试读取锁定提交的标题。只有两种 AI 模式会将取得的公开正文或公开标题发给 AI 生成摘要。
3. 仍未取得内容时，标签构建使用上游名称和标签，分支构建使用分支和短提交号。

这三种模式对通用 Git、工作区和绑定 Git 凭证的项目继续使用套件名称和实际打包版本，不读取私有提交标题，也不将私有内容发送给 AI。

## 批量初始化与开发定位

[批量监测](../operations/operations.md#批量初始化上游检测)清单和单项创建使用相同字段。非 GitHub 主机须同时出现在打包环境和目标平台的授权列表中。RELEASE、LATEST_TAG 的 prefix 是可选前缀，BRANCH、TAG 的 prefix 是必填的完整引用名。仅 RELEASE 可填 assetPattern，来源还需提供原生附件。监测清单不能增加授权或传入凭证。

| 入口 | 关键实现 |
| --- | --- |
| GET、PUT `/api/admin/upstream/forges` | [目录服务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitForgeCatalogImpl.java)只允许在授权来源内切换协议，保存时检查 revision |
| 保存、预览、定时检测 | [项目服务](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/UpstreamProjectServiceImpl.java)协调 Git 引用、凭证和检测快照 |
| 新增协议 | [API 路径](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitForge.java)、[发行选择](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/ForgeReleases.java)、[版本比较](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/GitVersions.java)、[附件边界](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/ForgeAssets.java) |
| 组包日志 | [锁定提交与回退顺序](../../server/src/main/java/com/morningtider/spk/upstream/service/impl/WorkflowChangelogs.java)、[模式回归](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/WorkflowChangelogsTest.java)、[本机 HTTPS Git 测试](../../server/src/test/java/com/morningtider/spk/gittransfer/WorkflowFileTest.java) |
| 回归测试 | [固定发行响应](../../server/src/test/java/com/morningtider/spk/upstream/service/impl/ForgeReleasesTest.java)、[批量清单](../../deploy/tests/test_monitors.py)、[管理端交互](../../web/tests/upstreamMonitors.test.mjs) |

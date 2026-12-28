# 第一次使用 SSPKS

[手册首页](../README.md) · [启动命令](quickstart.md) · [部署已有版本](../operations/operations.md)

先决定要验证哪一步。首次登录和浏览目录只需要平台服务。接入上游仓库、执行构建与在 NAS 上验收可以分开准备。

| 目标 | 准备环境 | 完成标志 |
| --- | --- | --- |
| 本机试用 | JDK 21、Maven、Node.js 22、npm、OpenSSL 和 curl | [本机快速开始](quickstart.md)的三个接口返回预期结果，首个管理员能登录 |
| 部署套件站点 | [部署方式](../operations/operations.md)、持久化目录、NAS 可访问的公开 URL | 从 NAS 所在网络能访问目录和下载链接 |
| 只聚合其他站点的目录 | 已登录工作台，平台能访问上游 | [第三方套件源](../platform/sources.md)预览结果含预期包和原站链接 |
| 从仓库构建自己的包 | [Worker](../operations/worker.md)、对应架构和依赖 | [首次试跑](../projects/usage.md)有固定提交、构建日志和候选 SPK |
| 证明套件能升级 | 旧版本、测试数据和[隔离测试机](../verification/README.md) | 升级前后样本可读、服务可用，恢复结果有记录 |

## 三个常用地址

假设平台的对外地址为 `https://spk.example`。部署时将它替换为自己站点的地址。

- 浏览器访问 `https://spk.example/` 查看公开套件。
- 访问 `https://spk.example/#admin` 管理项目和运行记录。开发环境使用 Vite 打印的地址。
- DSM 套件中心默认填写 `https://spk.example/repository`。只有反向代理已配置 DSM 请求分流时，才使用站点根地址。

`SPK_PUBLIC_BASE_URL` 只填外部站点地址。NAS 访问 `127.0.0.1` 会连接 NAS 自己。目录能打开但套件无法下载时，核对目录返回的 `link` 在 NAS 网络中是否可达。

## 如何完成第一次演练

1. 在空库注册管理员。已有平台直接登录，首次注册令牌无法重置已有密码。
2. 准备可分发的测试材料。先阅读[来源限制](../platform/source-policy.md)，再选择[项目接入路径](../projects/README.md)。
3. 只想验证构建时，先手工编排并设置人工审批。新仓库的自动接入可能立即入队，并在验收和审批通过后发布。
4. 在[运行监控](../operations/troubleshooting.md)记录运行 ID 和 SPK 摘要。要验证真实安装，用[候选包验收源](../platform/publishing.md#按设备验收候选包)或隔离设备。
5. 确定需要公开后才批准发布。使用[正式目录验证](../platform/publishing.md#验证目录和下载)核对版本与摘要。已发布表示目录可以提供该包，设备安装另有记录。

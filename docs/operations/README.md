# 部署、运维与排障

[手册首页](../README.md) · [部署和升级命令](operations.md) · [构建网络与工具目录](network.md) · [按症状排查](troubleshooting.md)

## 安装或升级

- 第一次开发试用按[快速开始](../getting-started/quickstart.md)。正式部署先确认对外 URL、数据卷、初始化方式和反向代理，再选择 [Compose](operations.md#docker-compose-部署) 或 [Linux systemd](operations.md#java-21-与-systemd-部署)。
- [已有 macOS 实例升级](operations.md#升级已安装的-macos-实例)沿用已有安装目录和 LaunchDaemon。升级包暂存、目标机预检、正式切换是三个独立操作。
- 更新前排空在途任务、保留旧程序并完成[平台备份与隔离恢复演练](platform-backup.md)。切换后核对健康状态、管理员登录、Worker 心跳、目录查询和下载。数据库和制品的恢复需单独验证。

## 管理执行资源

| 需求 | 手册与判断依据 |
| --- | --- |
| 两个标签需要不同工具版本 | [从 Python 3.12 升到 3.13，核对目录和镜像拉取出口](project-adaptation.md) |
| 查看服务器与进程用量 | [平台、Worker、群晖监控与页面刷新](monitoring.md) |
| 为公开仓库启用正式队列验证 | [创建自动验证流水线与配置 Worker](../projects/automatic-verification.md) |
| 从零验证一批公开 GitHub 仓库 | [独立 Worker 选入口、构建、组包和运行检查](cold-delivery.md) |
| 注册第一台执行机 | [Worker 运行方式](worker.md)说明凭证、镜像与租约。先核对预检，再试跑一个任务 |
| 同一主机开多个实例 | [接入受管实例池](resources.md#接入受管实例池)后在「构建配置 → Worker 与队列」设固定数或常驻数、最大数。核对进程号与回收记录 |
| 主机资源足够却不扩容 | 查看[调度条件](resources.md#按资源调度)、[架构匹配](worker-architecture.md)以及实际排队任务 |
| 调整启动配置中的业务参数 | [工作台运行参数、部署限制和恢复默认值](runtime-settings.md) |
| 公司代理或镜像加速配置 | [分别设置六类网络出口](network.md#一分别配置六类出口)，再[核验版本目录](network.md#二核验并切换版本目录)。版本查询与镜像下载独立授权 |
| 构建失败或 Worker 断电 | [核对补试额度、执行许可与资源诊断](build-recovery.md) |
| 预览超时或需要离线构建 | 查[诊断与恢复](network.md#五诊断与恢复)、[目录缓存](network.md#三同步与复用目录缓存)和目标 Worker 的[实际镜像](worker.md#构建镜像缓存) |
| 上游升级后工具要求发生变化 | 先核对[新旧配方复核规则](network.md#四预设和修订如何复核)，再看[自动构建设计](../development/automatic-build.md) |
| 自动构建选择镜像、私有仓库、代理和备用源 | [分生态设置依赖源](dependency-sources.md) |
| 源码或固定依赖下载失败 | 区分[版本检查和取源](resources.md#什么时候下载)、[离线依赖准备](automatic-dependencies.md)和构建脚本内联网 |
| 统计占用或清理空间 | 从[存储与清理预览](storage.md)核对制品、缓存和日志。缩容释放实例，池缓存按预算单独清理 |

## 按现象定位

- [定时检查跳过或长时间排队](troubleshooting.md#调度检查和运行分开看)
- [GitHub 额度、凭证与网络](troubleshooting.md#github-版本检查失败)
- [源码成功，但脚本、构建或组包失败](troubleshooting.md#取源构建和组包)
- [目录为空、下载慢或续传失败](troubleshooting.md#目录为空或下载停滞)
- [启动、升级与清理](troubleshooting.md#启动升级与清理)

交接时保留版本、修订、运行 ID、节点、尝试编号、Worker 实例、失败前后的日志和时间范围。脱敏后再共享日志，避免附上令牌、私钥和生产数据。

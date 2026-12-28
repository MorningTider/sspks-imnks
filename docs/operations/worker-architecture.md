# 按目标架构分配 Worker

[手册首页](../README.md) · [部署与运维](README.md) · [Worker 配置](worker.md) · [流水线配置](../projects/configuration.md)

## 配置节点

一个 Worker 进程只领取一种目标的任务。为不同节点分配独立账号和工作目录，便于在「运行监控」区分宿主架构、执行目标和最近上报时间。先升级平台和执行端，再启用 ARM64。

| 节点 | 配置 | 可领取的目标 |
| --- | --- | --- |
| x86_64 | 省略配置或使用 `SPK_WORKER_TARGET_PLATFORM=linux/amd64` | `linux/amd64` |
| ARM64 | `SPK_WORKER_TARGET_PLATFORM=linux/arm64` | `linux/arm64` |
| 现有 ARM64 宿主上的 amd64 容器环境 | 保留原配置，确认 Docker 能运行 amd64 镜像 | `linux/amd64` |

HTTP Worker 在执行端服务的环境文件配置该变量。同机 systemd 示例使用 `/etc/sspks-worker.env`。Java 本机执行模式由平台进程把环境变量传给本地工具。重启相应服务后，在构建历史核对任务的目标平台，在阶段详情核对实际镜像平台。

Worker 从所在系统读取宿主架构。声明 ARM64 目标时，Worker 和领取接口都要求宿主为 ARM64。旧执行端未上报目标时仍只领取 amd64 任务。执行端账号应仅交给可信节点，服务端不能独立证明远端机器的硬件架构。

## 路由规则

- 新建组包任务按已批准修订的 `INFO.arch` 识别目标。表示同一 CPU 架构的多个 DSM 平台标识可共用一份修订。未识别的标识或同时包含两种 CPU 架构的声明不能入队。不同架构请分开组包。
- 分离式应用构建结合矩阵目标与使用这份应用归档的组包修订确定架构。两者冲突时需要调整修订或拆分应用构建节点。任务标识和 BuildKit 层缓存区分目标架构。
- 升级前已入队的任务、未指定架构的独立脚本、没有组包目标的旧构建和 `noarch` 组包沿用 amd64。要让已有流程切换到 ARM64，请保存相应修订并发起新运行。重试已有任务沿用原目标。
- 服务端先按目标筛选队列，再结合流水线协议与节点能力分配任务。无匹配节点时保留排队状态，构建历史提示「暂无匹配架构的在线 Worker」。HTTP 节点超过 90 秒未上报时视为离线。节点已在线但任务仍排队时，还需要检查协议版本、资源额度和预检结果。

## 镜像和原生导出

在镜像缓存页选择目标平台后再准备仓库镜像或导入离线归档。相同摘要同时只能有一个排队或执行中的镜像准备任务。给另一种架构预热同一索引时，等待前一个任务结束，再选择新目标提交。镜像实际存放在领取任务的机器上，其他同架构机器需要自行准备本地镜像。

构建容器使用指定目标的镜像变体，Worker 校验创建后的镜像 ID 和平台。服务端核对回传的镜像和阶段证据是否与任务目标一致。配置 BuildKit 时应为每台机器准备对应平台的构建器镜像。新生成的 Buildx 命令读取 `$SPK_WORKER_TARGET_PLATFORM`。已有自定义命令中的固定平台、工具链、基础镜像和依赖需要按目标核对，平台不会改写已审批的脚本。

原生导出检查 ELF 入口、加载器和依赖库的架构。平台组包还会在读取 `package.tgz` 时核验原生可执行文件及共享库的 ELF 头。Compose 预载会核验镜像配置。嵌套压缩包里的二进制、安装后再下载的文件以及 DSM 实机运行结果，需要通过对应架构的设备验收确认。

## 本机验证组包架构

在仓库根目录运行[离线检查脚本](../../deploy/tools/verify_worker_architecture.py)。先准备与目标一致、可信的本地 Linux 镜像，镜像需要提供 `/bin/sh`、`uname`、`head`。下面分别指定已缓存的镜像，只有 ARM64 宿主可执行 ARM64 检查。

```sh
SPK_WORKER_TARGET_PLATFORM=linux/arm64 python3 -B deploy/tools/verify_worker_architecture.py "$LOCAL_ARM64_IMAGE"
SPK_WORKER_TARGET_PLATFORM=linux/amd64 python3 -B deploy/tools/verify_worker_architecture.py "$LOCAL_AMD64_IMAGE"
```

脚本按本机镜像 ID 启动断网只读容器，不自动拉取镜像或挂载主机目录。它读取容器架构及其中的真实 ELF 程序，调用 Worker 的组包和校验逻辑，在临时目录生成并销毁测试 SPK。输出包含宿主、容器架构、镜像 ID 和包摘要。ARM64 主机还会尝试用另一目标校验同一包，预期 `foreignTargetRejected` 为 `true`。仅验证本机镜像和组包器，跨节点任务分配、实际应用的编译及 DSM 安装仍需另外验收。

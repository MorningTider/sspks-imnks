# 可选的只读 NAS Agent

当平台无法主动访问 NAS 的 SSH 端口时，可由 NAS 定期发起 HTTPS 请求，提交设备信息和套件清单。在“设备管理”登记已有 NAS 的主机名、环境与分组，SSH 用户名和凭证都可留空。每个 Agent 只绑定一个设备 ID。配对不授予 SSH、终端、安装或升级权限。

## 准备连接

- NAS 需要 Python 3.9 以上版本、可读取设备与套件信息的本机账号及 HTTPS 出站连接。Agent 只采集本机信息，不开放监听端口。令牌和轮换期间的临时凭证保存在运行账号的独立目录中。
- 服务端支持直连 HTTPS。经 HTTPS 反向代理接入时，在平台服务设置 `SPK_AGENT_HTTPS_PROXY_IP` 为平台实际看到的单一可信代理 IP。代理须覆盖客户端提交的 `X-Forwarded-Proto` 为 `https`，保留 `Authorization` 和 `Content-Length`。只让该可信代理访问后端，禁用请求头和正文日志。不要把共享出口地址或任意外部地址设为可信代理。
- [统一 HTTPS 配置](../deploy/nginx-platform-https.conf)仅向 Agent 开放配对、轮换和上报的 POST 路径。若 Nginx 与平台部署在同一主机并按示例通过回环地址连接，设 `SPK_AGENT_HTTPS_PROXY_IP=127.0.0.1`。后端需要保留实际连接地址，设 `SERVER_FORWARD_HEADERS_STRATEGY=none`，不要启用 Tomcat RemoteIpValve 改写地址或协议。无法核实连接来源时，仅拒绝 Agent 通信。
- 客户端校验 TLS 证书和主机名，不跟随重定向。私有 CA 在配对时添加 `--ca /受信目录/ca.pem`。平台 URL 为 HTTPS 根地址，不包含工作台路径、用户名或参数。
- 将同一发行包的 `sspks_agent.py` 和 `inventory.sh` 放在 NAS 同一目录。源码对应 `deploy/sspks_agent.py` 和 `server/src/main/resources/device/inventory.sh`。确保脚本由 root 或运行账号持有，组用户和其他用户不可写。客户端只执行该采集脚本，服务器无法通过响应下发命令。

## 配对、上报和轮换

1. 在目标设备的 Agent 面板生成配对码，复制设备 ID。配对码只显示一次，有效期五分钟，重新签发将作废旧码。已经配对的设备须先解绑。
2. 在 NAS 的交互终端执行下列第一条命令，替换地址和设备 ID，在隐藏输入提示中粘贴配对码。第二条命令立即上报一次。最后一条命令以前台方式运行，每轮结束 60 秒后再采集，适合由设备现有的进程管理器托管。

```sh
python3 sspks_agent.py pair --url https://packages.example.org --device 00000000-0000-0000-0000-000000000000
python3 sspks_agent.py run --once
python3 sspks_agent.py run
```

3. 用同一账号执行 `python3 sspks_agent.py rotate` 主动轮换令牌。新令牌在 NAS 生成，服务端只保存摘要，成功后旧令牌立即失效。配对或轮换时网络中断，运行 `python3 sspks_agent.py recover` 核对待确认令牌。恢复流程只发送心跳，不变更 NAS 上的套件。
4. 在平台解绑会撤销配对码、上报令牌和该通道留存的快照。当前清单来自 Agent 时，解绑还会撤销对应设备的临时验收源及渠道订阅。客户端遇到认证拒绝会退出。换机时先解绑，再在新机重新配对。停用设备会拒绝心跳，重新启用后可重启原客户端。

默认状态目录为 `~/.config/sspks-agent`，权限 0700。令牌文件权限 0600。自定义目录时在每个子命令前使用相同的 `--state /专属目录`。如果配对已失效且本机仍有状态文件，确认平台已解绑后再使用新的专属目录。不要把令牌或配对码放在命令参数、URL、公共日志或版本库中。

## 快照如何生效

- 心跳仅记录最后在线时间和只读能力。成功采集时一并上报固定脚本输出。采集失败时仅发送心跳，旧快照的时间不会被刷新。
- 平台与 SSH 采集共用清单解析器。上报正文不超过 2 MiB，采样时间须在过去三分钟内，设备时钟超前容差为 30 秒，未来时间最多记至服务端收到的时刻。机型与已登记快照不一致时会拒绝上报。
- 上报只刷新独立缓存。管理员显式选择 Agent 同步或通过该通道预检时才使用其快照。较旧的 Agent 数据不能覆盖更新的 SSH 结果。有效期内多次预检可复用同一快照，保留原始采样时间。
- 普通同步及周期同步继续使用 SSH。两个通道互不自动回退。Agent 无法按需检查任意套件数据路径，未验证的项目应视为未知。实际安装或升级仍需独立授权。

## 本地回归

在仓库根目录运行 `python3 -B deploy/test_sspks_agent.py` 和 `mvn -f server/pom.xml -Dtest=DeviceAgentApiTest,DeviceApiTest,DsmInventoryTest test`。测试使用模拟 HTTPS 客户端、隔离数据库和 MockMvc，不会连接真实 NAS。

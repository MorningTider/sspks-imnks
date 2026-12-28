# DSM 内外网下载分流

[手册首页](../README.md) · [工作台与发布](README.md)

NAS 仍订阅原来的公开 `/repository`。工作台按这次目录请求的来源，为已发布的本地 SPK 和对应图标同时选择内网或公开下载入口。第三方聚合套件继续使用原站地址，工作台在聚合预览中标为「原站直连」。含令牌的临时验收源保留原入口。

## 启用分流

先确认两个入口都将 `/downloads/` 下的文件请求转发到同一套 SSPKS。反向代理需要保留 `HEAD`、`Range`、`If-Range`、`ETag` 和 `Content-Range`，关闭下载文件的压缩和内容重写。内网入口应只向授权的网络开放，优先使用 NAS 信任的 HTTPS 证书。

在平台服务环境或 Compose 的 `.env` 中设置以下参数，重启或重建服务使配置生效。示例域名和地址需要替换。

~~~dotenv
SPK_PUBLIC_BASE_URL=https://spk.example
SPK_LAN_BASE_URL=https://spk.lan.example
SPK_LAN_CLIENT_CIDRS=192.168.10.25/32,fd00:10::25/128
SPK_DOWNLOAD_TRUSTED_PROXIES=127.0.0.1,::1
~~~

| 参数 | 含义 |
| --- | --- |
| `SPK_PUBLIC_BASE_URL` | 原有的对外公布入口，未匹配或来源不明时使用 |
| `SPK_LAN_BASE_URL` | 内网下载入口，可包含反向代理路径前缀，两种入口都不要带 `/repository`、凭证、查询串或片段 |
| `SPK_LAN_CLIENT_CIDRS` | 允许使用内网入口的客户端网段，多个网段用逗号分隔。只授权单台设备使用 IPv4 的 `/32` 或 IPv6 的 `/128`，授权子网可用 `192.168.10.0/24` |
| `SPK_DOWNLOAD_TRUSTED_PROXIES` | 可选。平台直接连接的可信代理 IP 列表，逗号分隔，仅填单个 IP。直连平台时留空 |

不配置后三项时保持原有行为。开启后必须同时配置两个入口和至少一个客户端网段。非法地址、带主机位的网络地址、回环客户端网段和全网段会使平台拒绝启动。回环 IP 可以作为可信代理。安装包来源审批和可见版本规则保持不变，网络分流不提供文件访问控制。

## 核实代理边界

- 直连时只按连接对端判断。非可信节点携带转发地址头时使用公开入口。客户端设置 `Host`、查询参数或设备型号都无法指定下载域名。
- 通过代理时，仅在连接对端位于可信代理名单时使用一条由代理覆盖写入的 `X-Forwarded-For`。缺失、重复、多跳或无法解析时返回公开入口。最后一跳应核实真正连接来源并覆盖该头。切勿原样转发客户提交的值。仓库提供的 [Nginx 示例](../../deploy/nginx/nginx-platform-https.conf) 已使用 `proxy_set_header X-Forwarded-For $remote_addr`。
- 可信代理必须使用独占的来源 IP。若同一 Docker 网关或 NAT 地址也代表其他客户端，请先隔离平台监听端口，避免客户端绕过代理直达后端。请使用平台实际看到的连接地址。代理在宿主机、应用在容器内时，这个地址可能与回环地址不同。
- 关闭 Spring 与 Tomcat 自动处理转发头的设置。可在平台进程显式设置 `SERVER_FORWARD_HEADERS_STRATEGY=none`。云平台有默认转发策略时需显式关闭。请勿另外配置 RemoteIpValve。其他代理不要缓存或重写目录 JSON。目录响应带 `Cache-Control: no-store`，切换时先清除代理已有的目录缓存。旧版 [macOS 独立只读源](../../deploy/macos/macos-dsm-source.conf) 已自行重写地址，建议使用同一公开入口验证平台分流。
- 经过公网出口或多级代理时，平台可能只能看到出口地址。优先通过内网 DNS 将同一目录域名解析到内网入口，避免把整个公网出口加入客户端白名单。

## 从两个网络验证

用工作台中同一个已发布版本的 SHA-256，分别从获准的 LAN 客户端和外网客户端执行 [源校验工具](../../deploy/tools/verify-dsm-source.py)。两个网络使用相同的目录 URL，将 `--expected-download-base` 分别设为内网和公开入口。示例沿用工具默认的 DS920+ 参数。

~~~sh
python3 deploy/tools/verify-dsm-source.py \
  https://spk.example/repository "$PACKAGE_ID" "$VERSION" \
  --dsm-minor 2 --dsm-build 69057 \
  --expected-download-base https://spk.lan.example \
  --expected-sha256 "$APPROVED_SHA256"
~~~

其他机型可传入 `--unique`、`--arch` 和 `--dsm-major`，并填入真实 DSM 次版本和构建号。旧版日志比对和保存验收引用仍使用工具默认机型。

指定预期入口后工具直连目录和文件，不使用环境代理，不跟随跳转。校验包括 GET 和 POST 目录一致性、SPK 地址、已声明图标的地址和 PNG 文件头、文件大小、MD5、SHA-256、强 ETag、分段内容及过期续传条件。每次会完整下载一个 SPK，建议在切换前使用两个网络分别验证。服务端无法代替 NAS 探测其网络可达性，也不会在下载中途自动切换入口。

要停止分流，清空三项新增配置并重启平台，随后让 NAS 刷新目录。保留内网下载入口直至已开始的下载和续传结束。

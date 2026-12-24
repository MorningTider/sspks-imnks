# 预编译二进制原生 SPK 样例

[流水线入门](../../docs/spk-workflow/usage.md) · [准备离线依赖](../../docs/spk-workflow/worker.md#构建依赖缓存)

这个样例用 Caddy 的官方 Linux amd64 发行附件生成原生 SPK。构建步骤保留原始可执行文件及许可证，并加入一个由 DSM 启停脚本调用的前台启动入口。

1. 在「构建与上游 → 上游资源 → Git 项目配置」配置 `https://github.com/caddyserver/caddy`，版本来源选正式 Release，部署策略选「必须原生」。本例对应 `v2.11.9`。
2. 检测该发行版后，对 `caddy_2.11.9_linux_amd64.tar.gz` 执行「准备构建依赖」。上游附件 SHA-256 为 `5b8cb7faf8726a2028ad96a66e54e6e81e8f361bc6175e5d22bbd997cc5177fb`。复制平台返回的**依赖归档 SHA-256** 给构建步骤。
3. 增加 Bash 构建步骤，选用包含 Bash 和 GNU tar 的固定 `linux/amd64` 镜像。工作目录填 `.`，命令填入 [caddy-stage.sh](caddy-stage.sh) 的内容，产物路径填 `app`。
4. 在套件配置中填写 `geminilake` 架构并启用启动。启动命令填 `./app/launch.sh`，就绪命令填 `curl --fail --silent --max-time 1 http://127.0.0.1:18091/`。保存并审批修订后提交构建。

验收服务只监听回环地址。默认页在首次启动时写入持久目录 `site`。已有页面在重启和升级时继续使用。

[Caddy v2.11.9 发行版](https://github.com/caddyserver/caddy/releases/tag/v2.11.9) · [Caddy 文件服务命令](https://caddyserver.com/docs/command-line#caddy-file-server)

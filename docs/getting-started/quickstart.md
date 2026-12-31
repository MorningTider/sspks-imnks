# 本机快速开始

[文档导航](../README.md) · [起步与环境](README.md) · [正式部署](../operations/operations.md) · [首条流水线](../projects/usage.md)

目标是在一台开发机上打开工作台、创建首个管理员，并验证 DSM 可以使用的目录协议。此步骤不需要 NAS、模型服务或构建 Worker。已有运行实例要升级时，请直接看[部署手册](../operations/operations.md)。

## 1. 启动后端

准备 JDK 21、Maven、Node.js 22、npm、OpenSSL 和 curl。两个终端都从仓库根目录开始。以下命令使用 POSIX shell。

在终端一执行。输出的随机值是首个管理员的初始化令牌，请私下保存，用完清除。此处为试用创建临时目录，保留既有实例的数据。记下第二行输出的路径，方便下次启动时复用。

```sh
cd server
export SPK_ADMIN_SETUP_TOKEN="$(openssl rand -hex 32)"
printf '%s\n' "$SPK_ADMIN_SETUP_TOKEN"
export SPK_PUBLIC_BASE_URL=http://127.0.0.1:8090
export SPK_DEMO_DIR="$(mktemp -d)"
export DATABASE_URL="jdbc:sqlite:$SPK_DEMO_DIR/platform.db"
export SPK_STORAGE="$SPK_DEMO_DIR/artifacts"
printf '%s\n' "$SPK_DEMO_DIR"
mvn spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

不设隔离路径时，从 `server/` 启动会使用 `server/data/platform.db` 和 `server/data/artifacts/`。服务会初始化空库。端口默认为 8090，前端开发代理也指向此端口。

## 2. 启动前端并注册

在终端二执行。

```sh
cd web
npm ci
npm run dev
```

1. 打开 Vite 输出的地址，点击「管理工作台」或在地址后加 `/#admin`。
2. 空库会显示「注册用户」。输入账号、密码和第一步的 64 位小写十六进制令牌。首个账号取得管理员权限。后续注册的账号为普通用户。
3. 登录后确认侧栏出现「套件发布」和「项目与流水线」。新库的「安装包列表」为空。已有管理员时请用原账号登录，初始化令牌不能重置密码。

## 3. 核对接口

在另一个终端执行。DSM 查询使用 DS920+ 和 DSM 7.4-90080 作为示例。`--data-urlencode` 会把型号末尾的加号正确编码。

```sh
curl -fsS http://127.0.0.1:8090/api/health
curl -fsS http://127.0.0.1:8090/api/public/packages
curl -fsS http://127.0.0.1:8090/repository \
  --data-urlencode 'unique=synology_geminilake_920+' \
  --data 'arch=geminilake&major=7&minor=4&build=90080'
```

| 查询 | 正常结果 |
| --- | --- |
| 健康状态 | `data.status` 为 `UP` |
| 网页目录 | 空库返回 `data: []` |
| DSM 目录 | 空库返回 `packages: []`，使用 DSM 的协议结构 |

开发环境的 `127.0.0.1` 仅供本机访问。接入 NAS 时，按[部署手册](../operations/operations.md)配置 NAS 可达的公开地址和反向代理。前端开发代理只转发 `/api` 和 `/downloads`，直接测试 `/repository` 请使用后端端口。

## 4. 选择下一步

- 准备从源码构建时，先[注册 Worker](../operations/worker.md)，再[保存并运行流水线](../projects/usage.md)。
- 只想展示外部目录时，先[测试解析规则和预览聚合](../platform/sources.md)。无需执行本地组包。
- 停止试用时，在两个终端分别按 Ctrl+C。在终端一执行 `unset SPK_ADMIN_SETUP_TOKEN` 清除变量。要继续试用，保持 `DATABASE_URL` 和 `SPK_STORAGE` 指向刚才的目录，重新运行后端与前端启动命令，使用已有管理员登录。系统可能清理临时目录，长期使用请选用持久卷。

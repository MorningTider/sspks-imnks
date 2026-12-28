# 服务端开发与排障

[工程规范](../AGENTS.md) · [架构与表结构](../docs/development/architecture.md) · [本机启动](../docs/getting-started/quickstart.md) · [发行步骤](../deploy/README.md)

## 如何运行

在仓库根目录使用 JDK 21 和 Maven。首次启动按[快速开始](../docs/getting-started/quickstart.md)准备独立数据库、存储路径和首个管理员令牌。在已有工作台旁运行开发副本时，请用新的数据目录和空闲端口，不共用生产库。

```sh
cd server
mvn verify
mvn spring-boot:run -Dspring-boot.run.arguments=--server.address=127.0.0.1
```

向 `http://127.0.0.1:8090/api/health` 发起 GET 请求，应返回 UP。服务端端口由 `PORT` 指定，变更后同步调整开发代理。健康检查只覆盖进程与接口可用性，构建还需 Worker 正常在线并具备匹配的目标架构和工具。

## 查看平台服务器资源

管理员登录后可请求 `GET /api/admin/platform/monitor`。服务就绪时采集首个样本，之后每 60 秒采集一次。刷新页面只读取快照。每个服务进程在内存中保留最近一小时、最多 60 条样本，重启后重新积累。按 `data.samples` 从早到晚查看，末项的 `sampledAt` 是实际采样时间（UTC）。调度延迟时以该时间判断新鲜度，缺测值为 `null`，零值是有效读数。

- 系统 CPU 使用率、可用逻辑处理器数及内存以 JVM 可见的资源为准，容器部署可能受容器额度限制。已用内存取总量减空闲量，可能包含系统缓存。
- 磁盘显示 `SPK_STORAGE` 制品目录所在卷的总容量和服务可用空间。采样不遍历文件，目录不可读时仍可查看 JVM 指标。
- 进程指标包括 JVM 的 CPU 使用率、已用堆内存与上限、存活平台线程数和运行秒数。CPU 使用率单位为百分比，容量单位为字节。接口不返回主机名、目录路径或启动参数。

在 `server` 目录执行 `mvn -Dtest=PlatformMonitorApiTest,PlatformMonitorServiceTest,StorageApiTest test` 可回归权限、采样和卷容量读取。

## 按一次任务定位代码

入口是 [PlatformApplication](src/main/java/com/morningtider/spk/PlatformApplication.java)。业务模块位于 [com.morningtider.spk](src/main/java/com/morningtider/spk)。

| 动作 | 模块 | 排查时先看 |
| --- | --- | --- |
| 登录和访问项目 | auth、projectaccess、common | 账号、会话、权限与统一异常响应 |
| 检测上游并生成任务 | upstream、gittransfer | 提交、版本来源、入口、已保存修订与去重结果 |
| Worker 领取与回传 | build | 队列、宿主心跳、租约、执行次数和最后一次失败阶段 |
| 核对设备和验收 | device、preflight、acceptance、verification | DSM 目标、验收条件、报告与待发布制品的对应关系 |
| 审批、签名、发布与回退 | artifact、signing、channel、repository | 版本状态、摘要、渠道与可见范围 |
| 外部源、存储及恢复 | source、feedhealth、storage、backup | 来源、文件引用、快照与恢复检查 |

改接口时先核对 Controller 的路径和权限、请求 DTO 与响应 VO，再沿 Service 到 Mapper 和 XML。业务判断应在服务层复用，工作台只展示权限和结果。按一次运行排查时，分别记录运行 ID、构建 ID 和尝试 ID，避免把重试后的错误归到第一次运行。

## 数据与发行边界

- [应用配置](src/main/resources/application.yaml)中默认数据库为相对工作目录的 `./data/platform.db`，制品目录为 `./data/artifacts`。分别用 `DATABASE_URL` 和 `SPK_STORAGE` 覆盖。SQLite 使用 WAL。运行中需使用[在线备份流程](../docs/operations/platform-backup.md)，单独拷贝主库文件可能遗漏最近事务。
- 在 [schema.sql](src/main/resources/db/schema.sql) 声明数据结构，变更要覆盖新库和旧库启动。SQL 与 Java Mapper 通过 [mapper](src/main/resources/mapper) 下同名文件对应。对队列、领取、取消和发布变更，须验证并发、幂等与失败后重试。
- [pom.xml](pom.xml) 将 Worker 的架构和验收声明、NAS Agent 作为资源打入 JAR。构建时保留同一版本的兄弟目录。修改绑定后要验证发行包中的两份声明一致。
- 修改前端接口时同步更新 [web](../web/README.md) 的类型与调用，修改任务契约时同步在 [Worker](../worker/README.md) 覆盖领取、执行和回传。运行 `bash tools/check.sh server` 可从仓库根目录执行验证。详细失败报告在 `server/target/surefire-reports/`。

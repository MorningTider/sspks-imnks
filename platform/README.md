# SPK 平台实施代码

JDK 21、Maven，Spring Boot 3.5.16；Vue 3 + Vite。现有 PHP 站继续保留。

## 本地运行

在 server 目录执行 `ADMIN_PASSWORD='至少12位的独立密码' mvn spring-boot:run`，端口 8090。
在 web 目录执行 `npm ci` 和 `npm run dev`，使用 Vite 显示的地址查看公开套件目录，点击「管理工作台」进入 `/#admin`。

默认 SQLite 数据库为 server/data/platform.db。MySQL/PG 使用 DATABASE_URL、DATABASE_USERNAME、DATABASE_PASSWORD 指定 JDBC 连接；当前基础表可启动创建，正式版本化迁移和三库验证尚待完成。

目前实现：会话登录和 CSRF、普通 TAR SPK 元数据检查、DS920+ 架构筛选、上传去重与版本冲突、草稿/发布/撤回、公开目录 API、中文套件搜索、已发布版本列表和安装包下载。

尚未完成：DSM 源协议、完整版本化元数据、真实安装验证、仓库检测、第三方源导入、Docker 构建、AI、审计和生产部署。发布状态仅代表人工发布，不等于实机验证。请勿接管生产源。

# Spring Boot 原生 SPK 构建样例

[流水线入门](../../docs/spk-workflow/usage.md) · [准备离线依赖](../../docs/spk-workflow/worker.md#构建依赖缓存)

两个 Maven 项目共用一个 Web 应用，通过 `/health/ready` 返回实际 Spring Boot 版本和 Java 主版本。父 POM 固定框架、Maven 插件及受管理的依赖版本。两版均用 JDK 21 编译。

| 样例 | Spring Boot | Web Starter |
| --- | --- | --- |
| `boot-3` | `3.5.16` | `spring-boot-starter-web` |
| `boot-4` | `4.0.10` | `spring-boot-starter-webmvc` |

在「构建与测试」中选择 Maven 模板。工作目录填 `examples/spring-boot/boot-3` 或 `examples/spring-boot/boot-4`，产物路径填 `target/application.jar`。固定项目提交与 `linux/amd64` JDK 21 镜像摘要，为相应项目准备并固定离线 Maven 依赖归档的 SHA-256。两个工作目录都需要保留同级的 `src` 目录。

应用以 `java -jar application.jar` 启动。DSM 启停脚本的启动命令需指向套件可用的 Java 21，并按实际监听地址设置就绪命令。样例提供可运行 JAR，Java 运行时通过项目的部署配置提供。

[Spring Boot 3.5 环境要求](https://docs.spring.io/spring-boot/3.5/system-requirements.html) · [Spring Boot 4.0 环境要求](https://docs.spring.io/spring-boot/4.0/system-requirements.html)

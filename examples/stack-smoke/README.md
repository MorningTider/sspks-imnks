# 多技术栈离线验证

[示例首页](../README.md) · [Worker](../../worker/README.md)

六个自建的命令行程序用于回答两个问题。Worker 能否从固定源码生成 SPK？从包里读出的产物在相同的 Linux 工具环境里能否运行？

| `--stack` | 构建方式 | 从 SPK 回读的内容 |
| --- | --- | --- |
| `c` | Bash 调用 GCC 编译 C17 | ELF 可执行文件 |
| `go` | Bash 调用 `go build`，关闭 CGO 和模块代理 | ELF 可执行文件 |
| `rust` | Bash 调用 `cargo build --release --offline` | ELF 可执行文件 |
| `node` | npm 模板执行 `npm ci` 和构建脚本，Node 去除 TypeScript 类型并检查语法 | JavaScript 文件 |
| `python` | Python 模板在离线环境用 flit_core 构建 wheel | 可由 Python 从 wheel 直接加载的模块 |
| `java` | Maven 模板执行离线 `package` | 包含主类的 JAR |

## 在仓库根目录运行

使用普通账号、Python 3.12、支持 `git archive --mtime` 的 Git、Bash 和本机 Docker。需要预先缓存 [run.py](run.py) 的 `SAMPLES` 中选定的 Linux amd64 镜像，镜像按摘要固定。ARM 主机需启用 amd64 容器仿真。构建和回读都使用 `--pull never` 和 `--network none`。脚本不会登记上游、连接平台或访问设备。

只验证指定的样本时可重复传入 `--stack`。例如，下面两项只需缓存相应镜像。

```sh
python3 -B examples/stack-smoke/run.py --stack c --stack node
```

完整验证另需本机 JDK 21、Maven 3.9、含 [POM](java/pom.xml) 所列插件及传递依赖的可信 Maven 缓存，以及已核准的 flit_core 3.12.0 wheel。将命令中的路径换成本机实际位置。

```sh
python3 -B examples/stack-smoke/run.py \
  --maven-repo "$HOME/.m2/repository" \
  --flit-wheel /path/to/flit_core-3.12.0-py3-none-any.whl
```

Java 样本先在宿主临时目录中使用 Maven 离线构建一次，只允许从指定的本地文件仓库读取依赖。Worker 接收所需的 JAR 和 POM，在容器里从源码重新构建。Python 样本在复制 wheel 前比对脚本中固定的 SHA-256。其余样本无需外部依赖。仅在可信的示例目录中运行。

## 如何判定结果

脚本为每个样本在临时目录生成独立 Git 树，不创建提交。它调用 [build-spk.sh](../../worker/build-spk.sh) 核对工具版本、构建、组包，再调用 [validate_spk](../../worker/sspks/packaging/sspks_package.py) 检查元数据、脚本、载荷及原生 ELF 架构。把预期版本从 `1.0.0-1` 改成 `1.0.0-2` 后，校验必须拒绝同一个包。最后只读取预期文件，在新的隔离容器内运行，核对样本独有的标准输出。

结果目录为 `outputs/stack-smoke-<随机后缀>/`。每轮保留日志、生成的 SPK 和 `results.json`，其中记录通过项的源码树、工具版本、实际镜像、产物路径、摘要和程序输出。任一环节失败时进程返回非零，优先查看对应的日志。即使目录中已有 SPK，也要核对该项是否通过回读。

这些样本没有常驻服务。启动脚本会返回失败，包内也不附带语言运行时。此验证不覆盖上游识别、联网解析、任务调度、DSM 安装、升级或发布。生成的 SPK 只用于本地检查。

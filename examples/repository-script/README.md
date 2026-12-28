# 只验证仓库脚本的出包路径

[最小脚本](.spk/build.sh) 接收一个参数，即容器内的目标 SPK 文件路径。它用于检查 Worker 执行、归档和草稿回传，不包含可供用户安装的应用。请在独立测试仓库中将示例放在根目录的 `.spk/build.sh`，保留执行权限，使用已审核的测试镜像和私有草稿流程。

在示例目录下执行以下命令可检查外层归档及元数据。示例中的版本、架构和包名仅是测试数据。实际项目须替换元数据、载荷、安装与升级脚本并完成验收。

```sh
out=$(mktemp -d)
./.spk/build.sh "$out/sample.spk"
tar -tf "$out/sample.spk"
tar -xOf "$out/sample.spk" INFO
```

参见[项目配置](../../docs/projects/configuration.md)和[Worker 操作手册](../../docs/operations/worker.md)。

# 公开 Git 仓库的正式流水线自动验证

[开发手册](README.md) · [操作说明](../projects/automatic-verification.md) · [自动选入口及验证范围](../operations/cold-delivery.md#入口和实际检查范围) · [正式流水线验证记录](git-workflow-verification.md) · [早期独立命令验证](git-cold-delivery.md)

## 服务边界

管理员在工作台调用下列接口。会话、管理员权限和写请求的 CSRF 校验沿用平台接口。

| 方法及路径 | 请求 | 结果 |
| --- | --- | --- |
| `POST /api/admin/upstream/projects/auto-verify` | 仅 `repository`，值为公开 GitHub HTTPS 地址 | 新项目标识 `projectId` 和首轮运行 `run` |
| `POST /api/admin/upstream/projects/{projectId}/workflow/auto-verify` | 无请求体 | 已有分支或标签项目的首轮运行 |
| `POST /api/admin/upstream/projects/{projectId}/workflow/runs` | 无额外参数 | 再次解析远端引用并建立独立的手动运行 |
| `GET /api/admin/upstream/projects/{projectId}/workflow/runs/{runId}` | 无 | 节点记录、构建和制品标识 |

1. `WorkflowVerificationServiceImpl` 先通过受管 Git 出口解析引用。新仓库的分支和提交来自同一次远端 HEAD 读取。对引用查询失败最多尝试三次。已有项目在写事务内再次核对项目和编排状态。项目、内置验证配方、两节点编排和初始运行在同一事务提交。
2. `WorkflowDefinitions` 将验证配方限制在 Git 资源和 `BUILD_SPK` 两个节点。按项目和绑定的修订 ID 直接查已批准配方，不受最近修订列表的长度影响。手动重跑在远端查询后再次核对项目和编排快照。工作流执行器按正常轮询创建构建任务。定时检测沿用上游去重策略。用户主动新建的运行使用新标识，同一次运行的相同节点仍幂等。任务按运行和节点分配独立包标识，不与同项目的发布版本争用。
3. `BuildTaskServiceImpl` 验证配方、匿名仓库、提交和任务类型。只允许搭载依赖源协议并声明能力 21 或 22 的 Worker 领取，21 不包含 BuildKit。旧版 19、20 继续处理原任务。管理员统一授权执行镜像目录，Git 仓库及浏览器都不能向该配方传脚本、额外依赖或执行镜像。
4. HTTP Worker 和本机 Worker 共用 `worker.build`。每个租约禁用共享依赖缓存，新建目录，拉取并比对固定提交。在取得执行许可后进入离线构建，在第二个断网容器从组好的 SPK 取出载荷并执行断言。任务使用正式心跳、取消、限额和上传流程。
5. `AutoVerification` 检查完整阶段、实际镜像、平台、禁用安装的脚本及 `validate-spk` 阶段唯一一条 `SPK_AUTO_VERIFY` 回执。回执中的提交必须与任务一致，摘要必须与服务端实际接收的 SPK 一致。校验失败返回 `0040155`，执行端回报上传阶段失败。平台将成功制品标为 `VERIFICATION_ONLY`，不签名、不发布。验证探针只确认目标行为，不能证明项目没有其他问题。

## 用全新平台复验

在仓库根目录使用 JDK 21、可访问 Docker 引擎的普通用户和[配置完毕的 Python 执行环境](../operations/cold-delivery.md)。准备独立目录中的 `projects.json` 和 `catalog.json`。前者是非重复的 `组织/仓库` 字符串数组，不接收提交号、命令、工具、工作目录和预期结果。后者是管理员维护的可信工具镜像与可选 Composer 固定输入。

```bash
(cd server && mvn verify)
python3 -IB tools/verify-workflows.py server/target/spk-platform-1.0.0.jar \
    "$work/projects.json" "$work/catalog.json" "$work/new-run" --workers 2
```

- 运行器拒绝已经存在的目标目录，复制当前安装清单和新构建的 JAR，使用全新的 SQLite、制品目录、临时账号和 Worker 工作区。平台仅监听回环地址。不会选择远程生产平台，不调用独立批处理命令，也不写数据库来改变结果。
- 全部项目都通过管理员接口提交，后台调度真实构建。Worker 通过本机 HTTP 领取任务。全局并发与单主机并发取自 `--workers`。可选 `--repeat` 会在同一项目立即再触发一次，用于验证重复运行独立、相同节点轮询幂等。
- 每个项目完成后只读核对平台阶段记录、构建标识、实际制品文件和运行回执，结果保存在 `report.json`。只认属于 `attempt-succeeded` 的日志，不能用前一次失败尝试的回执。每条均需状态成功、摘要相同、回执一致、运行与构建及制品标识独立。阶段的 `elapsedMs` 是从领取任务到进入该阶段的累计毫秒数。命令结束时还要确认工具目录、Worker 文件与平台 JAR 未变化。平台状态和记录留在批次目录，运行器在正常退出时关闭进程、清除一次性的 Worker 凭证。
- 回归用例包括 `WorkflowAutoVerifyTest`、`AutoVerifyFlowTest`、`worker/tests/test_auto_verify.py`、`web/tests/workflowAutoVerify.test.mjs` 和 `web/tests/browser/workflow-auto-verify.mjs`。浏览器用例使用接口模拟，不能代替上述真实联网复验。

# 验证登录用户能否看到 DSM 主菜单入口

[手册首页](../README.md) · [验收与设备](README.md)

[流水线验收](acceptance-workflow.md)中的「DSM 菜单注册」检查套件注册链接、入口配置和资源。登录用户能否看到入口，还受账号权限、菜单分页和显示状态影响。使用[浏览器检查工具](../../deploy/tools/verify_dsm_menu.mjs)在**隔离测试 NAS** 上单独核对。工具只生成本地报告，不写入平台、不替代流水线验收或审批。生产设备不适用。

## 准备输入

使用可加载 Playwright 的 Node.js 运行环境和 Chromium 浏览器。可通过 `SSPKS_MENU_PLAYWRIGHT_MODULE` 指向已安装的 Playwright 模块入口，使用 `SSPKS_MENU_BROWSER` 指定本机 Chrome 可执行文件。设备 HTTPS 证书需被浏览器信任。无需保存浏览器登录状态。

1. 选择在测试机上已通过且包含「DSM 菜单注册」通过记录的任务，从 `GET /api/admin/acceptance?runId=…` 的 `data` 中取该任务对象作为 `task`。任务完成后同步设备，从 `GET /api/admin/devices` 取同台设备作为 `device`。只需要以下示例中的字段。机器标识、主机、套件版本和运行状态必须一致。设备快照需晚于任务完成时间，并在 5 分钟内完成复核。
2. 按实际环境填写 `origin`，仅包括 HTTPS 协议、设备主机和端口。填写准备使用的账号类型 `ADMIN` 或 `USER`，无需提供用户名、密码、令牌或 Cookie。账号类型由操作者申明，工具不读取用户资料。
3. 在隔离设备对应的 DSM 版本中核对页面元素。示例中的菜单选择器只用于演示。按实际页面填写 `menu`（主菜单容器）、`item`（每个应用）、`label`（应用内显示标题的子元素）。只接受单个类名、ID 或 role、data 属性选择器。将 `attribute` 指向应用元素中存放入口标识的 `id` 或 `data-*` 属性。填写 SPK 的 `dsmappname` 和当前语言显示的准确名称。名称可重复，入口标识必须唯一。未找到能核实应用身份的属性时记录待复核，不应只凭同名文本判定通过。
4. 将输入保存在本地受限文件中。以下为结构样例，时间、主机、摘要、选择器和标识均需换成测试环境的真实记录。工具校验本地导出的记录，没有对其进行在线鉴真。

```json
{
  "origin": "https://nas.example.invalid:5001",
  "accountClass": "USER",
  "task": {
    "id": "acceptance-task-id",
    "deviceId": "lab-device-id",
    "host": "nas.example.invalid",
    "artifactId": "artifact-id",
    "packageId": "demo",
    "version": "1.0-2",
    "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "completedAt": 1800000000000,
    "state": "PASSED",
    "checks": [{ "item": "DSM 菜单注册", "verdict": "PASS" }]
  },
  "device": {
    "id": "lab-device-id",
    "host": "nas.example.invalid",
    "enabled": true,
    "environment": "TEST",
    "status": "ONLINE",
    "lastSyncAt": 1800000010000,
    "snapshot": {
      "packages": [{ "packageId": "demo", "version": "1.0-2", "status": "RUNNING" }]
    }
  },
  "entry": {
    "menu": "#main",
    "item": ".item",
    "label": ".title",
    "attribute": "data-app-id",
    "title": "应用 A",
    "appId": "com.sspks.demo"
  }
}
```

## 采集与复核

从仓库根目录用交互终端运行。

```sh
node deploy/tools/verify_dsm_menu.mjs --isolated-test lab-menu.json > menu-report.json
```

工具会打开独立的临时浏览器。在该窗口手动登录，回终端按回车，60 秒内切回浏览器并打开主菜单。请在 5 秒内切换到目标应用所在页，保持菜单和应用标题可见。工具核实当前站点及唯一菜单容器、应用标识、标题、可见范围和遮挡，随后关闭临时浏览器。不会提交账号信息、截图、读取输入框内容或保存其他应用列表。若不同用户应有不同权限，分别执行并保留两份报告。

标准输出为一行 JSON，正常采集时含设备、任务、制品、版本、摘要、应用标识、账号类型、快照时间、采集时间与结果。按任务 ID 和制品摘要关联到测试记录。即使菜单注册通过，也需根据下面的独立结果判断。

| 退出码 | 结果 | 含义 |
| --- | --- | --- |
| 0 | `PASS` | 在当前登录用户的可见菜单内唯一匹配应用标识及显示标题 |
| 1 | `FAIL` | 找不到目标应用、应用隐藏或标题不一致。检查权限、应用标识与菜单分页 |
| 2 | `REVIEW` | 输入或设备快照不适用、浏览器失败、站点不一致、选择器或证据不足。核对 `reason` 后重新采集 |

本地回归运行 `node --test deploy/tests/test_verify_dsm_menu.mjs`。测试用浏览器拦截所有页面请求并返回内存样本，覆盖证据不匹配、生产设备拒绝、同名冒用、隐藏、遮挡、重复、缺失标识及跨站场景。现场测试须另行在已授权的隔离 DSM 上完成。

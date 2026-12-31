# 工作台前端

[菜单与功能](../docs/README.md#按工作台菜单查找) · [本机启动](../docs/getting-started/quickstart.md) · [服务端](../server/README.md) · [工程规范](../AGENTS.md)

## 开发环境

使用 Node.js 22 和 npm。在仓库根目录执行以下命令，按锁文件安装依赖并启动本机开发服务器。

```sh
cd web
npm ci
npm run dev
```

打开 Vite 输出的本机地址，在地址末尾添加 `/#admin` 进入管理台。[开发代理](vite.config.js)将 `/api` 和 `/downloads` 转至回环地址的 8090 端口。连接失败时先确认后端已启动、端口一致。401 时核对当前站点的会话，403 时检查账号和项目授权。避免在浏览器存储、前端配置或错误日志中保存服务密钥。

## 从页面找到实现

| 位置 | 职责 | 新增功能时要同步的内容 |
| --- | --- | --- |
| [main.ts](src/main.ts)、[App.vue](src/App.vue) | 启动、页面入口与公共状态 | 导航、访问控制和返回路径 |
| [pages](src/pages) | 组织业务页面 | 加载、空数据、失败、刷新和只读状态 |
| [components](src/components) | 表单、列表、对话框、流水线编辑器 | 明确输入和事件，保留标签、焦点与键盘操作 |
| [api](src/api)、[types](src/types) | 请求和契约 | DTO 字段、可选值、分页和错误处理 |
| [utils](src/utils) | 可测试的转换与展示规则 | 不依赖具体套件或仓库的合成样本 |
| [style.css](src/style.css) | 共享样式和响应式布局 | 长名称、换行、窄屏、表格滚动与按钮对齐 |
| [tests](tests) | Node 回归测试 | 正常、失败和边界条件 |

以新增调度参数为例，先确认服务端返回的类型、可选值和允许编辑的角色。再接入表单与请求，覆盖旧修订缺少该字段、非法输入、保存冲突和重新加载。项目差异通过配置返回，界面不按套件名填默认值。

## 自动刷新与资源监控

看板通过 [useRefreshInterval](src/utils/useRefreshInterval.ts) 绑定稳定的场景名和默认秒数，在工具栏使用 [RefreshInterval](src/components/RefreshInterval.vue)。同一组视图共用一个选择。用 `usePolling` 按可见性和业务条件刷新，零表示关闭。首次加载、手动刷新、请求错误和在途更新冲突由使用方处理。页面轮询只读，不能触发任务、续租或远程采集。

监控数据按实际时间升序传给 [ResourceTrends](src/components/ResourceTrends.vue)，缺测用 `null`，零值原样显示。切换采样对象后重置固定点。检查桌面和手机下的读数、单位、焦点和键盘定位，核对[指标来源与含义](../docs/operations/monitoring.md)。

## 提交前检查

在 `web/` 依次运行以下命令，或从仓库根目录运行 `bash tools/check.sh web`。

```sh
npm run typecheck
npm test
npm run format:check
npm run build
```

类型检查覆盖所有 Vue 和 TypeScript 源文件。格式检查还覆盖 Java 源码，`npm run format` 会写入文件，执行后检查差异。生产产物位于 `web/dist/`，通过[统一部署入口](../deploy/README.md)与同一版本的服务端一起交付。

涉及交互时，在桌面与窄屏分别检查菜单、表单、弹窗、长文本、按钮换行与横向滚动。涉及权限时，用有权和无权的测试账号分别操作，并确认服务端拒绝越权请求。离线测试无法替代这些操作。

### 可选的下拉菜单浏览器测试

在 `web/` 运行 `node tests/browser/select-menu.mjs`。此项独立于 `npm test`，需要另行准备 Playwright 和 Chromium。默认加载 Node 可解析的 `playwright` 模块及其浏览器。也可用 `PLAYWRIGHT_DIR` 指向已有的 `node_modules/playwright` 目录，用 `CHROMIUM_PATH` 指向本机 Chrome 或 Chromium 可执行文件。

[浏览器用例](tests/browser/select-menu.mjs)在内存中挂载实际菜单和全局样式，无需后端。桌面 1280 px 与模拟触屏 360 px 均应通过键盘、禁用分组、动态选项、表单值同步和弹窗边界检查。

在同样的浏览器环境下运行 `node tests/browser/trusted-bindings.mjs`，可用模拟的管理员接口检查无项目时的受信模板编辑、切换保护、审批与历史回滚。该用例同时挂载实际页面、下拉菜单及确认弹窗，覆盖桌面键盘与窄屏触摸操作。

运行 `node tests/browser/trusted-import.mjs` 可在桌面和窄屏中检查「上传记录 → 版本详情 → 可信导入」。用例在本地模拟来源记录、核验结果与授权状态，覆盖独立输入摘要、选择 DSM 目标、取消确认、人工批准、撤销和切换历史版本。它不向真实平台提交安装包，也不操作 NAS。

### 规则弹框和独立终端

使用上述 Playwright 环境运行以下检查。接口、工作台用户和设备均为本地合成数据，不连接真实设备。

- `node tests/browser/language-rules.mjs` 验证内置工具分组、标记文件逐组增删、粘贴上限、取消与焦点恢复、选择预设、失败重试和恢复默认。扩展工具单独保存，其他规则顺序不变。
- `node tests/browser/list-fields.mjs` 验证升级、验收和配方表单中列表的增删、参数空格、必填状态和窄屏布局。
- `node tests/browser/build-environment.mjs` 覆盖构建环境各分区，包括从空预设进入配置、返回新增工具、切到工具目录预览新模板。
- `node tests/browser/dependency-catalog.mjs` 用模拟接口在 1280、900 和 360 像素宽度下验证依赖源管理、代理选择、文件核验与修订冲突。进入「构建环境 → 依赖源 → 管理依赖源」，按语言与依赖类型新增国内镜像或私有仓库，或启停内置源。保存目录后点「添加到出口草稿」，在主页面排列首选与备用源，为每一项选择代理，点「保存全部生态」后生效。通过「管理代理」维护可选代理。检测和文件核验由平台执行，使用固定样本，不读取 Worker 凭据。实际下载情况以 Worker 上报为准。
  「镜像缓存 → 手动预热镜像」用例还会检查配置指引的导航与聚焦、主备站点顺序、标签解析失败后保留输入、按目标架构锁定摘要、用原摘要重新准备和离线归档上传。页面只向平台提交镜像引用与架构，标签解析与仓库授权由后端执行。真实镜像下载需在已配置的 Worker 上验证。
  「服务连接与代理 → 网络出口」和「镜像缓存」共用[仓库与代理弹窗](src/components/NetworkCatalogDialog.vue)。用例模拟网络目录的 GET 和 PUT，检查预热仓库变更、最多 8 个备用站的顺序维护、HTTP 代理登记、修订冲突、只读部署和六类出口的草稿保留。启用在线维护后，保存目录只更新选项。每类出口仍需在网络出口中选择并保存策略。Docker 引擎的代理由宿主机维护。
- `node tests/browser/device-terminal.mjs` 验证管理员和普通成员从设备详情打开独立标签页。使用内存剪贴板与本机回环服务模拟 SSH，检查选区、右键菜单、查找、字号、粘贴确认、清屏、全屏、中断、主动断开及远端退出时关页、拦截关页后返回工作台、刷新断开与撤权。真实 SSH 连接另行验证。

/** 同一份菜单用于侧栏、面包屑和搜索。业务流程的内部跳转沿用原有标识。 */
export interface MenuItem {
    id: string;
    label: string;
    keywords?: string;
}

export interface MenuGroup {
    title: string;
    icon: string;
    items: MenuItem[];
}

export const workGroups: MenuGroup[] = [
    {
        title: "套件发布",
        icon: "M3 7 12 2l9 5v10l-9 5-9-5z M3 7l9 5 9-5M12 12v10M8 4.5l9 5",
        items: [
            { id: "packages", label: "安装包列表", keywords: "SPK 套件目录" },
            { id: "upload", label: "上传安装包", keywords: "SPK 导入" },
            { id: "reviews", label: "发布审批", keywords: "审核" },
            { id: "releases", label: "发布渠道" },
            { id: "sources", label: "第三方套件源", keywords: "外部 同步" },
        ],
    },
    {
        title: "项目与流水线",
        icon: "M4 6h6v5H4z M14 14h6v5h-6z M10 8.5h7V14M7 11v5.5h7",
        items: [
            { id: "project-space", label: "项目空间" },
            {
                id: "upstream",
                label: "上游资源",
                keywords: "资源库 Git 项目配置 自动接入",
            },
            {
                id: "workflow",
                label: "流水线编排",
                keywords: "构建与上游 节点 触发",
            },
            { id: "workflow-library", label: "模板市场与迁移" },
            {
                id: "schedules",
                label: "调度任务",
                keywords: "定时 计划 执行记录",
            },
            { id: "approval-inbox", label: "待我审批", keywords: "审核" },
        ],
    },
    {
        title: "设备与验收",
        icon: "M3 4h18v12H3z M8 20h8M12 16v4 M9 10l2 2 4-4",
        items: [
            {
                id: "devices",
                label: "群晖服务器",
                keywords: "设备管理 NAS SSH 终端 命令行",
            },
            { id: "acceptance", label: "验收任务", keywords: "设备验收" },
            {
                id: "auto-acceptance",
                label: "自动验收",
                keywords: "受信绑定 验收模板 策略 报告",
            },
        ],
    },
    {
        title: "构建资源",
        icon: "M3 7 12 3l9 4-9 4zM3 12l9 4 9-4M3 17l9 4 9-4",
        items: [
            {
                id: "build-environments",
                label: "工具目录",
                keywords:
                    "构建环境 工具版本目录 配置版本目录 锁定记录 编译器 匹配预览 镜像站",
            },
            {
                id: "projects",
                label: "项目构建环境",
                keywords: "项目环境适配 工具锁",
            },
            {
                id: "images",
                label: "镜像缓存",
                keywords: "Docker 镜像预热 上传 导入 仓库",
            },
            { id: "dependencies", label: "依赖归档", keywords: "离线 上传" },
            { id: "docker", label: "Docker 资源", keywords: "容器 镜像 回收" },
            { id: "storage", label: "资源与存储", keywords: "容量 磁盘 清理" },
        ],
    },
    {
        title: "运行监控",
        icon: "M2 12h5l3-8 4 16 3-8h5",
        items: [
            {
                id: "run-monitor",
                label: "流水线运行监控",
                keywords: "进度 失败",
            },
            {
                id: "build-history",
                label: "构建任务记录",
                keywords: "构建历史",
            },
            { id: "workflow-logs", label: "日志检索" },
            {
                id: "worker-status",
                label: "Worker 节点",
                keywords: "实例 进程 资源趋势 节点与实例",
            },
            {
                id: "platform-monitor",
                label: "平台服务器监控",
                keywords:
                    "CPU 内存 磁盘 交付健康 上游变更 版本复核 项目版本对照 历史最高 撤版 重新发布 标签移动 补查 修订",
            },
            { id: "events", label: "平台事件" },
        ],
    },
];

export const configurationGroups: MenuGroup[] = [
    {
        title: "网络与下载",
        icon: "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20M2 12h20M12 2c-6 5-6 15 0 20 6-5 6-15 0-20",
        items: [
            {
                id: "network",
                label: "服务连接与代理",
                keywords:
                    "HTTP 网络出口 Docker 镜像拉取 镜像站 管理仓库与代理 GitHub API 备用代理 读取超时",
            },
            {
                id: "dependencySources",
                label: "依赖源",
                keywords:
                    "国内 多站 镜像 仓库 自动切换 代理 超时 Node.js npm pnpm Yarn Python PyPI Java Maven Go Rust Cargo NuGet .NET PHP Composer",
            },
            {
                id: "routes",
                label: "锁文件镜像与时限",
                keywords: "依赖镜像源 下载映射 超时",
            },
            {
                id: "resource-fetch",
                label: "源码与依赖获取",
                keywords: "Git 缓存 重试 续传",
            },
            {
                id: "git-credentials",
                label: "Git 凭证",
                keywords: "账号 令牌 GitHub",
            },
        ],
    },
    {
        title: "构建配置",
        icon: "M3 6h3m4 0h11M3 12h11m4 0h3M3 18h5m4 0h9M6 4h4v4H6zM14 10h4v4h-4zM8 16h4v4H8z",
        items: [
            { id: "presets", label: "环境预设", keywords: "构建环境 固定镜像" },
            {
                id: "languageRules",
                label: "语言与工具规则",
                keywords: "构建环境 编译工具 模板",
            },
            {
                id: "catalogPolicy",
                label: "目录与上传设置",
                keywords: "工具目录 离线 缓存 上传限制",
            },
            {
                id: "workers",
                label: "Worker 与队列",
                keywords: "调度配置 实例池 自动扩缩容 重试 额度",
            },
            {
                id: "discovery",
                label: "定时检查与发现",
                keywords: "上游检查 GitHub 调度",
            },
        ],
    },
    {
        title: "发布配置",
        icon: "M12 2 4 5v6c0 5 3.5 8.5 8 11 4.5-2.5 8-6 8-11V5zM8.5 11l2.5 2.5L16 9",
        items: [
            { id: "signing", label: "套件签名", keywords: "证书" },
            { id: "publishing", label: "校验与发布保护", keywords: "发布策略" },
            {
                id: "retention",
                label: "保留与归档",
                keywords: "日志 保留期限 草稿",
            },
        ],
    },
    {
        title: "通知与告警",
        icon: "M4 17h16l-2-4V9a6 6 0 0 0-12 0v4zM10 20q2 3 4 0M12 2v1",
        items: [
            {
                id: "notifications",
                label: "通知配置",
                keywords: "邮件 Webhook",
            },
            {
                id: "monitoring",
                label: "告警与通知重试",
                keywords: "超时 阈值",
            },
        ],
    },
    {
        title: "AI 配置",
        icon: "M10 3c1 6 2 8 8 9-6 1-7 3-8 9-1-6-2-8-8-9 6-1 7-3 8-9zM19 2v6M16 5h6",
        items: [
            { id: "ai", label: "模型服务" },
            { id: "budgets", label: "计费与预算" },
            { id: "ai-mcp", label: "MCP 服务" },
            { id: "mcp-access", label: "MCP 接入令牌" },
            { id: "ai-skills", label: "Skill", keywords: "技能" },
        ],
    },
    {
        title: "系统管理",
        icon: "M3 4h18v16H3zM3 9h18M9 9v11M6 6.5h.1M9 6.5h.1",
        items: [
            { id: "account", label: "账号设置", keywords: "修改密码" },
            { id: "member-access", label: "成员授权", keywords: "角色 权限" },
            { id: "audit", label: "账号审计" },
            { id: "settings", label: "部署信息", keywords: "版本 配置入口" },
        ],
    },
];

export const menuGroups = [...workGroups, ...configurationGroups];

export const environmentPanels = [
    "catalog",
    "projects",
    "presets",
    "images",
    "docker",
    "languageRules",
    "dependencySources",
    "dependencies",
    "storage",
    "catalogPolicy",
] as const;
export type EnvironmentPanel = (typeof environmentPanels)[number];
export function environmentPanel(id: string) {
    if (id === "build-environments") return "catalog";
    return environmentPanels.find((panel) => panel === id);
}
export function panelSection(panel: EnvironmentPanel) {
    return panel === "catalog" ? "build-environments" : panel;
}

export function filterMenu(groups: MenuGroup[], input: string) {
    const words = input.trim().toLowerCase().split(/\s+/);
    if (!words[0]) return groups;
    return groups
        .map((group) => ({
            ...group,
            items: group.items.filter((item) => {
                const text = [group.title, item.label, item.keywords]
                    .join(" ")
                    .toLowerCase();
                return words.every((word) => text.includes(word));
            }),
        }))
        .filter((group) => group.items.length);
}

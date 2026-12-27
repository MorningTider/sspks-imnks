import type {
    ResourceFetchSettings,
    Strategy,
    PolicyOrigin,
} from "../api/resourceFetch";
import type { WorkflowStep } from "../api/upstreamWorkflow";

export const scopeName: Record<PolicyOrigin, string> = {
    default: "内置默认",
    global: "全局",
    project: "项目",
    node: "流水线节点",
};

const nodeLabels = {
    BUILD_APPLICATION: "构建应用",
    BUILD_SPK: "构建 SPK",
    PACKAGE_SPK: "组装 SPK",
    SCRIPT: "脚本",
};

export function fetchNodes(steps: WorkflowStep[]) {
    const nodes: { id: string; name: string }[] = [];
    function visit(steps: WorkflowStep[], idPrefix = "", namePrefix = "") {
        for (const step of steps) {
            const id = idPrefix + step.id;
            if (Object.hasOwn(nodeLabels, step.kind)) {
                const label =
                    step.name ||
                    nodeLabels[step.kind as keyof typeof nodeLabels];
                nodes.push({
                    id,
                    name: namePrefix + label + " · " + step.id.slice(0, 8),
                });
            } else if (
                (step.kind === "FOR_EACH" || step.kind === "REPEAT") &&
                step.call?.projectId == null &&
                step.call?.steps
            ) {
                visit(
                    step.call.steps,
                    id + "/",
                    namePrefix + (step.name || step.id.slice(0, 8)) + " / ",
                );
            }
        }
    }
    visit(steps);
    return nodes;
}

const strategyName: Record<Strategy, string> = {
    "local-cache": "本地缓存",
    "git-fetch": "Git 直拉",
    "git-batch-fetch": "分批拉取",
    "source-archive": "官方归档",
};

export function strategyLabel(strategies: Strategy[]) {
    return strategies.map((key) => strategyName[key]).join(" → ");
}

export function availableStrategies() {
    const options: Strategy[][] = [];
    const orders: Strategy[][] = [
        ["git-fetch", "git-batch-fetch"],
        ["git-batch-fetch", "git-fetch"],
        ["git-fetch"],
    ];
    for (const cached of [true, false])
        for (const order of orders)
            for (const fallback of [true, false]) {
                const chain = [...order];
                if (cached) chain.unshift("local-cache");
                if (fallback) chain.push("source-archive");
                options.push(chain);
            }
    return options;
}

export function activeStrategies(settings: ResourceFetchSettings) {
    return settings.strategies.filter((key) => {
        if (key === "local-cache") return settings.cacheEnabled;
        if (key === "git-batch-fetch") return settings.batchEnabled;
        if (key === "source-archive") return settings.archiveFallback;
        return true;
    });
}

export function budgetError(settings: ResourceFetchSettings) {
    if (settings.lowSpeedSeconds > settings.timeoutSeconds)
        return "低速等待不能超过 Git 总时限。";
    if (
        settings.archiveFallback &&
        settings.timeoutSeconds + settings.archiveTimeoutSeconds > 1020
    )
        return "开启归档回退时，Git 和归档下载时限合计最多 1020 秒。";
    return "";
}

type NumberField = {
    [K in keyof ResourceFetchSettings]: ResourceFetchSettings[K] extends number
        ? K
        : never;
}[keyof ResourceFetchSettings];
type ToggleField = {
    [K in keyof ResourceFetchSettings]: ResourceFetchSettings[K] extends boolean
        ? K
        : never;
}[keyof ResourceFetchSettings];

interface FieldGroup {
    title: string;
    help: string;
    fields: (
        | [NumberField, string, number, number]
        | [ToggleField | "backoff", string]
    )[];
}
export const fieldGroups: FieldGroup[] = [
    {
        title: "缓存与重试",
        help: "以下设置适用于 Git 源码和已声明的固定依赖下载。缓存由 Worker 在本地管理。",
        fields: [
            ["cacheEnabled", "启用缓存"],
            ["cacheMaxMiB", "缓存上限（MiB）", 128, 1048576],
            ["maxAttempts", "最大尝试次数", 1, 5],
            ["backoff", "重试间隔"],
        ],
    },
    {
        title: "Git 源码拉取",
        help: "Git 尝试共用总时限。只有满足条件的公开 GitHub 仓库能回退到官方源码归档，需要 Git 提交的任务跳过归档。",
        fields: [
            ["timeoutSeconds", "Git 总时限（秒）", 1, 900],
            ["lowSpeedSeconds", "低速等待（秒）", 1, 900],
            ["archiveFallback", "允许归档回退"],
            ["archiveTimeoutSeconds", "归档时限（秒）", 1, 900],
        ],
    },
    {
        title: "增量与分批拉取",
        help: "增量更新可复用同一仓库旧提交中的对象。分批拉取需要上游支持，跨任务续传还需启用本地缓存。",
        fields: [
            ["incremental", "增量更新"],
            ["batchEnabled", "分批拉取"],
            ["batchSize", "每批对象数", 1, 1000],
            ["concurrency", "并发上限", 1, 16],
            ["adaptive", "动态调整"],
            ["resume", "断点续传"],
        ],
    },
];

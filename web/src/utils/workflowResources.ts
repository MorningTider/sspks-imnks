import type { UpstreamResource } from "../api/upstreamResources";
import type {
    WorkflowDependency,
    WorkflowStep,
    WorkflowValuePort,
} from "../api/upstreamWorkflow";

const strings = (...names: string[]): WorkflowValuePort[] =>
    names.map((name) => ({ name, type: "STRING" }));
const record = (
    name: string,
    type: WorkflowValuePort["type"],
): WorkflowValuePort => ({ name, type });

export const resourceModes = [
    { value: "GIT", label: "项目 Git 源码", inputs: [] },
    {
        value: "PROJECT_RELEASE",
        label: "项目 Release",
        inputs: strings("suffix"),
    },
    {
        value: "RELEASE",
        label: "指定仓库 Release",
        inputs: strings("repository", "tag", "suffix"),
    },
    {
        value: "WEBSITE",
        label: "官网下载页",
        inputs: strings("url", "suffix", "sha256"),
    },
    {
        value: "WEBSITE_RELEASE",
        label: "官网下载页 · 发行版本占位符",
        inputs: strings("url", "suffix", "repository", "tag"),
    },
    {
        value: "DIRECT",
        label: "HTTPS 直链 SPK",
        inputs: strings("url", "sha256"),
    },
    {
        value: "CATALOG",
        label: "第三方套件源",
        inputs: strings(
            "sourceId",
            "sourceUrl",
            "packageId",
            "unique",
            "arch",
            "firmware",
        ),
    },
    {
        value: "UPLOAD",
        label: "本地上传或平台已有套件",
        inputs: strings("artifactId"),
    },
    {
        value: "ARCHIVE",
        label: "HTTPS 应用归档",
        inputs: strings("url", "sha256"),
    },
    {
        value: "STORED_ARCHIVE",
        label: "平台已有归档",
        inputs: strings("sha256"),
    },
    {
        value: "LOCAL_APPLICATION",
        label: "本地应用归档",
        inputs: [],
    },
    {
        value: "BINARY",
        label: "HTTPS 二进制文件",
        inputs: strings("url", "sha256", "name"),
    },
    {
        value: "SOURCE_ARCHIVE",
        label: "固定 Git 提交的源码归档",
        inputs: strings("repository", "commit"),
    },
];

export const resourceLabels: Record<string, string> = {
    repository: "Git 仓库",
    tag: "发行标签",
    suffix: "SPK 文件名后缀",
    url: "页面或下载地址",
    sha256: "预期 SHA-256",
    commit: "固定提交 SHA",
    release: "固定发行版",
    name: "附件文件名",
    path: "源码内锁文件",
    platform: "目标平台",
    python: "CPython ABI",
    sourceMode: "无匹配 wheel 时",
};

export const dependencyTypes = {
    NPM: {
        label: "npm 锁文件",
        inputs: strings("repository", "commit", "path"),
        defaults: { path: "package-lock.json" },
    },
    PYTHON: {
        label: "Python uv 锁文件",
        inputs: strings(
            "repository",
            "commit",
            "path",
            "platform",
            "python",
            "sourceMode",
        ),
        defaults: {
            path: "uv.lock",
            sourceMode: "wheels",
        },
    },
    RELEASE: {
        label: "发行版附件",
        inputs: [record("release", "RELEASE"), ...strings("name")],
        defaults: {},
    },
    ARCHIVE: {
        label: "HTTPS 归档",
        inputs: strings("url", "sha256"),
        defaults: {},
    },
} satisfies Record<
    WorkflowDependency["kind"],
    {
        label: string;
        inputs: WorkflowValuePort[];
        defaults: Record<string, string>;
    }
>;

/** 只在新增资源时调用。多目标或版本冲突时让用户选择，绝不改写已保存的输入。 */
export function pythonResourceDefaults(
    architectures: string[],
    locks: string[],
): Record<string, string> {
    const platforms = new Set<string>();
    const abis = new Set<string>();
    for (const architecture of architectures) {
        for (const arch of architecture.split(/\s+/).filter(Boolean)) {
            if (arch === "noarch") continue;
            if (["amd64", "x86_64", "linux/amd64"].includes(arch))
                platforms.add("linux-x86_64");
            else if (
                ["aarch64", "armv8", "arm64", "linux/arm64"].includes(arch)
            )
                platforms.add("linux-aarch64");
            else platforms.add("");
        }
    }
    for (const lock of locks) {
        const [platform, ...pins] = lock.split(";");
        const python = pins.find((pin) => pin.startsWith("python="));
        if (!python) continue;
        platforms.add(
            platform === "linux/amd64"
                ? "linux-x86_64"
                : platform === "linux/arm64"
                  ? "linux-aarch64"
                  : "",
        );
        const minor = /^python=3\.(\d{1,2})(?:\.\d+){0,2}$/.exec(python)?.[1];
        abis.add(minor ? "cp3" + minor : "");
    }
    const defaults: Record<string, string> = {
        ...dependencyTypes.PYTHON.defaults,
    };
    const [platform] = platforms;
    const [abi] = abis;
    if (platforms.size === 1 && platform) defaults.platform = platform;
    if (abis.size === 1 && abi) defaults.python = abi;
    return defaults;
}

export const bindingChoices = {
    platform: [
        { label: "Linux x86_64", value: "linux-x86_64" },
        { label: "Linux aarch64", value: "linux-aarch64" },
    ],
    sourceMode: [
        { label: "仅收录 wheel", value: "wheels" },
        { label: "回退到锁定源码归档", value: "fallback" },
    ],
};

export function dependencyPorts(item: WorkflowDependency) {
    return dependencyTypes[item.kind].inputs.map((port) => ({
        ...port,
        name: item.name + "-" + port.name,
    }));
}

export function configurableOutputs(
    step: WorkflowStep,
): WorkflowValuePort[] | undefined {
    if (step.kind === "ENVIRONMENT")
        return (step.settings?.dependencies ?? []).map((item) =>
            record(item.name, "ARCHIVE"),
        );
    if (step.kind !== "RESOURCE") return undefined;
    switch (step.value) {
        case "GIT":
            return [
                ...strings("repository", "ref", "commit"),
                record("release", "RELEASE"),
            ];
        case "ARCHIVE":
        case "BINARY":
        case "STORED_ARCHIVE":
            return [record("archive", "ARCHIVE")];
        case "LOCAL_APPLICATION":
            return [record("archive", "ARCHIVE"), ...strings("version")];
        case "SOURCE_ARCHIVE":
            return [record("archive", "SOURCE_ARCHIVE")];
        default:
            return strings("artifactId", "packageId", "version", "sha256");
    }
}

export function requiresSourceConfirmation(mode: string) {
    return [
        "RELEASE",
        "WEBSITE",
        "WEBSITE_RELEASE",
        "DIRECT",
        "CATALOG",
    ].includes(mode);
}

/** 未声明跟踪能力的旧资源继续固定，选中新来源也需要显式启用跟随。 */
export function resourcePin(resource: UpstreamResource) {
    return {
        id: resource.id,
        revisionId: resource.revisionId,
        revision: resource.revision,
        name: resource.name,
        sha256: resource.location.sha256 ?? null,
        followLatest:
            resource.type === "RELEASE" &&
            resource.location.trackLatest === true
                ? false
                : undefined,
    };
}

/** 画布在保存前可以乱序，从跟随资源反向查找到入口的可达路径。 */
export function followsResource(steps: WorkflowStep[], roots?: string[]) {
    const byId = new Map(steps.map((step) => [step.id, step]));
    const visited = new Set<string>();
    const pending = steps
        .filter(
            (step) =>
                step.kind === "RESOURCE" &&
                step.value === "RELEASE" &&
                step.settings?.resource?.followLatest,
        )
        .map((step) => step.id);
    // 默认入口执行整张图。编辑中的自定义入口可能还没有选择起点。
    if (!roots) return pending.length > 0;
    while (pending.length) {
        const id = pending.pop()!;
        if (roots.includes(id)) return true;
        if (visited.has(id)) continue;
        visited.add(id);
        pending.push(...(byId.get(id)?.after ?? []));
    }
    return false;
}

export function detectsGit(step: WorkflowStep) {
    return (
        step.kind === "DETECT" ||
        (step.kind === "RESOURCE" && step.value === "GIT")
    );
}

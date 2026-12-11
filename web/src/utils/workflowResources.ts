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
        label: "项目 GitHub Release",
        inputs: strings("suffix"),
    },
    {
        value: "RELEASE",
        label: "指定 GitHub Release",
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
    repository: "GitHub 仓库",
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
            platform: "linux-x86_64",
            python: "cp314",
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

export function detectsGit(step: WorkflowStep) {
    return (
        step.kind === "DETECT" ||
        (step.kind === "RESOURCE" && step.value === "GIT")
    );
}

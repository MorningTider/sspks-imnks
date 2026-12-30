import definitions from "../../../worker/sspks/config/toolchains.json" with { type: "json" };

export const toolsByTemplate: Record<string, string[]> = Object.fromEntries(
    Object.entries(definitions).map(([key, row]) => [key, row.tools]),
);

export function managedTool(template: string) {
    return /^custom:([a-z][a-z0-9_-]{0,24}):(long|short|version)$/.exec(
        template,
    )?.[1];
}
export function templateTools(template: string) {
    const name = managedTool(template);
    return name
        ? [name]
        : Object.hasOwn(toolsByTemplate, template)
          ? toolsByTemplate[template]
          : [];
}

export const fixedImage =
    /^(?:[a-z0-9][a-z0-9./:_-]{0,240}@)?sha256:[0-9a-f]{64}$/;

export function parseToolVersions(source: string) {
    if (source.length > 1250)
        throw new Error("工具版本合计最多填写 1250 个字符。");
    const entries = new Map<string, string>();
    for (const row of source.split(/\r?\n/)) {
        if (!row.trim()) continue;
        const match =
            /^([a-z][a-z0-9_-]{0,24})\s*=\s*([0-9]{1,8}(?:\.[0-9]{1,8}){0,3})$/.exec(
                row.trim(),
            );
        if (!match)
            throw new Error(
                "请按「工具名=版本号」填写，名称以小写字母开头，版本仅含数字和点。",
            );
        if (entries.has(match[1]))
            throw new Error("工具 " + match[1] + " 重复，请只保留一个版本。");
        entries.set(match[1], match[2]);
    }
    if (entries.size > 20) throw new Error("每个环境最多填写 20 个工具。");
    return entries.size ? Object.fromEntries(entries) : null;
}

export function platformForArchitecture(arch: string) {
    if (arch === "x86_64" || arch === "amd64") return "linux/amd64";
    if (/^(armv8|aarch64|arm64)$/.test(arch)) return "linux/arm64";
    // 让服务端与实际调度共用同一份 DSM 芯片代号映射。
    if (/^[a-z0-9_]{1,40}$/.test(arch)) return arch;
    throw new Error("套件未声明唯一的目标架构，请核对 INFO。");
}

export function compactLock(lock: string) {
    return lock
        .replace(/;sha256=([a-f0-9]{10})[a-f0-9]{54}$/, ";SHA-256=$1…")
        .replace(
            /;(?:sha512|native512)=([a-f0-9]{10})[a-f0-9]{118}$/,
            ";SHA-512=$1…",
        );
}

export function automaticPresetLock(
    template: string,
    lock: string | null,
    dependency?: string | null,
) {
    return lock && !dependency
        ? { autoToolchain: "preset:" + template, toolchainLock: lock }
        : undefined;
}

export function toolchainLabel(mode: string): string {
    if (mode.startsWith("preset:"))
        return "环境预设 · " + toolchainLabel(mode.slice(7));
    const tool = managedTool(mode);
    if (tool)
        return (
            tool +
            " · " +
            (mode.endsWith(":long")
                ? "--version"
                : mode.endsWith(":short")
                  ? "-version"
                  : "version")
        );
    if (mode === "buildkit") return "BuildKit 客户端";
    if (mode === "script") return "脚本执行环境";
    return mode;
}

export function versionLockLabel(lock?: string | null) {
    return compactLock(lock ?? "")
        .split(";")
        .map((pair) => pair.replace("=", " "))
        .join(" · ");
}

export function lockSource(template: string | null) {
    if (!template) return "配方指定";
    if (template.startsWith("preset:")) return "自动匹配预设";
    return template === "buildkit" || template === "script"
        ? "已审批镜像探测"
        : "工具目录匹配";
}

const runtimes: Record<string, string> = {
    npm: "Node.js",
    pnpm: "Node.js",
    yarn: "Node.js",
    maven: "JVM",
    gradle: "JVM",
    go: "Go",
    python: "Python",
    pip: "Python",
    cargo: "Rust",
    cmake: "C/C++",
    dotnet: ".NET",
    composer: "PHP",
};

export function runtimeLabel(template: string) {
    const runtime = runtimes[template];
    return runtime && runtime.toLowerCase() !== template
        ? runtime + " · " + template
        : (runtime ?? template);
}

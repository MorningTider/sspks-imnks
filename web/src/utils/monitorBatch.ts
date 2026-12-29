import type { MonitorDraft } from "../api/monitorBatch";

export const maxMonitorBytes = 65536;
const fields = new Set([
    "name",
    "repository",
    "source",
    "prefix",
    "assetPattern",
    "minute",
]);

export function identity(repository: string) {
    const url = repository
        .trim()
        .replace(/\/$/, "")
        .replace(/\.git$/i, "");
    return /^https:\/\/github\.com\//i.test(url) ? url.toLowerCase() : url;
}

function validRepository(value: unknown): value is string {
    if (typeof value !== "string" || value.length > 255) return false;
    if (
        !/^https:\/\/[A-Za-z0-9.-]+(?::[0-9]{1,5})?\/[a-zA-Z0-9_.-]+(?:\/[a-zA-Z0-9_.-]+)*\/?$/.test(
            value,
        )
    )
        return false;
    try {
        const url = new URL(value);
        return (
            url.pathname === value.slice(value.indexOf("/", "https://".length))
        );
    } catch {
        return false;
    }
}

export function readMonitorPlan(text: string): MonitorDraft[] {
    if (new TextEncoder().encode(text).length > maxMonitorBytes)
        throw new Error("清单不能超过 64 KiB。");
    let drafts;
    try {
        drafts = JSON.parse(text);
    } catch {
        throw new Error("请检查 JSON 数组格式。");
    }
    if (!Array.isArray(drafts) || drafts.length === 0 || drafts.length > 50)
        throw new Error("每次可接入 1 至 50 个项目。");
    return drafts.map((draft, index) => {
        const row = "第 " + (index + 1) + " 项";
        if (
            !draft ||
            typeof draft !== "object" ||
            Object.keys(draft).some((key) => !fields.has(key))
        )
            throw new Error(row + "含未知字段，只支持公开版本检测配置。");
        const { name, repository, source, minute, prefix, assetPattern } =
            draft;
        if (
            typeof name !== "string" ||
            !name.trim() ||
            name.length > 120 ||
            !Number.isInteger(minute) ||
            minute < 0 ||
            minute > 59
        )
            throw new Error(row + "须填写名称和 0 至 59 的检查分钟。");
        if (!validRepository(repository))
            throw new Error(
                row + "须使用不含凭证或查询参数的 HTTPS 仓库地址。",
            );
        if (
            !["RELEASE", "LATEST_TAG", "TAG", "BRANCH"].includes(source) ||
            (prefix != null &&
                (typeof prefix !== "string" || prefix.length > 255)) ||
            (["BRANCH", "TAG"].includes(source) && !prefix?.trim()) ||
            (assetPattern != null &&
                (typeof assetPattern !== "string" ||
                    assetPattern.length > 128 ||
                    (assetPattern && source !== "RELEASE")))
        )
            throw new Error(row + "请核对版本来源、分支或标签和附件规则。");
        return draft;
    });
}

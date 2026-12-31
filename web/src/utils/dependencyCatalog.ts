import type { DependencyRepository } from "../api/dependencySources";

const basePattern =
    /^https:\/\/([a-z0-9.-]{1,253})(?::([1-9]\d{0,4}))?(?:\/[A-Za-z0-9_~-][A-Za-z0-9_.~-]*)*$/;
const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

export function repositoryIssue(
    item: DependencyRepository,
    rows: DependencyRepository[],
    originalId?: string,
) {
    if (!/^[a-zA-Z0-9_-]{1,64}$/.test(item.id))
        return "标识限 1 至 64 个英文字母、数字、下划线或短横线。";
    if (
        item.credential &&
        (item.kind !== "PRIVATE" || item.ecosystem.startsWith("tool-"))
    )
        return "只有 Worker 的私有仓库可以启用认证。";
    const parts = basePattern.exec(item.base);
    if (
        !parts ||
        item.base.length > 512 ||
        Number(parts[2] ?? 0) > 65535 ||
        !parts[1].split(".").every((name) => label.test(name))
    )
        return "请填写 HTTPS 地址，主机名使用小写，可带端口和路径前缀。请去除末尾斜线、参数和凭据。";
    for (const other of rows) {
        if (other.id === originalId) continue;
        if (item.id === other.id) return "此标识已被使用，请更换。";
        if (item.ecosystem === other.ecosystem && item.base === other.base)
            return "当前生态已登记此地址。";
    }
    return "";
}

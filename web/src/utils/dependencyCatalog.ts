import type {
    DependencyDirectory,
    DependencyEndpoint,
    DependencyRepository,
} from "../api/dependencySources";

const basePattern =
    /^https:\/\/([a-z0-9.-]{1,253})(?::([1-9]\d{0,4}))?(?:\/[A-Za-z0-9_~-][A-Za-z0-9_.~-]*)*$/;
const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

type Ecosystem = DependencyDirectory["ecosystems"][number];

export function protocolBase(ecosystem: Ecosystem) {
    return "https://" + ecosystem.origin + ecosystem.prefix;
}

export function defaultEndpoint(
    directory: DependencyDirectory,
    ecosystem: string,
): DependencyEndpoint | undefined {
    if (directory.defaults !== undefined)
        return directory.defaults.find((r) => r.ecosystem === ecosystem);
    const group = directory.ecosystems.find((r) => r.id === ecosystem);
    if (!group) return;
    return {
        id: "@official",
        ecosystem,
        base: protocolBase(group),
        kind: "OFFICIAL",
        credential: false,
    };
}

export function defaultName(directory: DependencyDirectory, ecosystem: string) {
    const entry = directory.ecosystems.find((e) => e.id === ecosystem);
    return entry &&
        defaultEndpoint(directory, ecosystem)?.base === protocolBase(entry)
        ? "官方源"
        : "默认源";
}

export function repositoryIssue(
    item: DependencyRepository,
    rows: DependencyRepository[],
    originalId?: string,
) {
    const isDefault = item.id === "@official";
    if (
        isDefault !== (item.kind === "OFFICIAL") ||
        (isDefault && (!item.builtin || item.credential))
    )
        return "默认源的标识和类型固定，不能启用认证。";
    if (!isDefault && !/^[a-zA-Z0-9_-]{1,64}$/.test(item.id))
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
        // 各生态的默认源共享保留标识，普通镜像标识全局唯一。
        if (other.id === "@official" && other.ecosystem !== item.ecosystem)
            continue;
        if (other.id === originalId) continue;
        if (item.id === other.id) return "此标识已被使用，请更换。";
        if (item.ecosystem === other.ecosystem && item.base === other.base)
            return "当前生态已登记此地址。";
    }
    return "";
}

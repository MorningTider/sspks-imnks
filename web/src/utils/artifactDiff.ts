import type { AdminArtifact } from "../api/adminPackages";
import type { SpkChange } from "../api/artifactDiff";

export const changeLabels = {
    added: "新增",
    removed: "移除",
    modified: "修改",
    permissions: "权限变化",
};

export const groupLabels = {
    SCRIPT: "脚本",
    CONFIG: "配置与元数据",
    PRIVILEGE: "套件权限",
    DEPENDENCY: "依赖文件",
    MENU: "DSM 菜单",
    PAYLOAD: "应用文件",
    ARCHIVE: "应用归档",
};

export function comparable(artifact: AdminArtifact) {
    return !["ARCHIVED", "PURGING", "PURGED", "DELETING"].includes(
        artifact.state,
    );
}

export function defaultBase(versions: AdminArtifact[], current: AdminArtifact) {
    const eligible = versions.filter(
        (item) => item.id !== current.id && comparable(item),
    );
    return (
        eligible.find(
            (item) => item.arch === current.arch && item.state === "PUBLISHED",
        ) ??
        eligible.find((item) => item.arch === current.arch) ??
        eligible[0]
    );
}

export function changeType(change: SpkChange) {
    if (!change.before) return "added";
    if (!change.after) return "removed";
    return "modified";
}

export function permissionsChanged({ before, after, group }: SpkChange) {
    return (
        group === "PRIVILEGE" ||
        Boolean(
            before &&
            after &&
            (before.mode !== after.mode ||
                before.uid !== after.uid ||
                before.gid !== after.gid),
        )
    );
}

export function countChanges(changes: SpkChange[]) {
    const counts = { added: 0, removed: 0, modified: 0, permissions: 0 };
    for (const item of changes) {
        counts[changeType(item)]++;
        if (permissionsChanged(item)) counts.permissions++;
    }
    return counts;
}

export function filterChanges(
    changes: SpkChange[],
    type: string,
    group: string,
    keyword: string,
) {
    const query = keyword.trim().toLowerCase();
    return changes.filter(
        (item) =>
            (!group || group === item.group) &&
            (!type ||
                (type === "permissions"
                    ? permissionsChanged(item)
                    : type === changeType(item))) &&
            (!query || item.path.toLowerCase().includes(query)),
    );
}

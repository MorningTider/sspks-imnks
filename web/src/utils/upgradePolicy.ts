import type { UpgradePolicy } from "../api/buildTasks";

function invalid(): never {
    throw new Error("策略 JSON 的字段或类型不正确，请检查后重新导入。");
}

function fields(
    value: unknown,
    keys: string[],
): asserts value is Record<string, unknown> {
    if (
        !value ||
        typeof value !== "object" ||
        Array.isArray(value) ||
        Object.keys(value).some((key) => !keys.includes(key))
    )
        invalid();
}

function strings(items: unknown) {
    if (!Array.isArray(items) || items.some((item) => typeof item !== "string"))
        invalid();
}

/** 导入只更新当前修订的草稿，路径和权限约束在服务端保存时再次校验。 */
export function parseUpgradePolicy(source: string): UpgradePolicy {
    const value: unknown = JSON.parse(source);
    fields(value, ["paths", "healthPort", "healthPath", "rules"]);
    strings(value.paths);
    if (value.healthPort != null && !Number.isInteger(value.healthPort))
        invalid();
    if (value.healthPath != null && typeof value.healthPath !== "string")
        invalid();
    const rules = value.rules;
    if (rules != null) {
        const text = [
            "versionField",
            "versionMode",
            "migrationMarker",
            "healthStatuses",
        ];
        fields(rules, [
            ...text,
            "optionalPaths",
            "checkPorts",
            "conflictPackages",
            "usePackagePort",
            "attempts",
            "scriptBackup",
        ]);
        if (
            text.some(
                (key) => rules[key] != null && typeof rules[key] !== "string",
            )
        )
            invalid();
        if (
            rules.versionMode != null &&
            rules.versionMode !== "PACKAGE" &&
            rules.versionMode !== "APPLICATION"
        )
            invalid();
        if (
            rules.checkPorts != null &&
            (!Array.isArray(rules.checkPorts) ||
                !rules.checkPorts.every(Number.isInteger))
        )
            invalid();
        if (rules.optionalPaths != null) strings(rules.optionalPaths);
        if (rules.conflictPackages != null) strings(rules.conflictPackages);
        if (
            rules.usePackagePort != null &&
            typeof rules.usePackagePort !== "boolean"
        )
            invalid();
        if (rules.attempts != null && !Number.isInteger(rules.attempts))
            invalid();
        const backup = rules.scriptBackup;
        if (backup != null) {
            const locations = ["pointer", "pointerField", "parent", "archive"];
            fields(backup, [
                ...locations,
                "requiredEntries",
                "optionalEntries",
            ]);
            if (
                locations.some(
                    (key) =>
                        backup[key] != null && typeof backup[key] !== "string",
                )
            )
                invalid();
            if ((backup.archive == null) === (backup.pointer == null))
                invalid();
            strings(backup.requiredEntries);
            if (backup.optionalEntries != null) strings(backup.optionalEntries);
        }
    }
    return value as unknown as UpgradePolicy;
}

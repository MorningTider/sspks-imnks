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

function validateLifecycle(value: unknown, hasSnapshot: boolean) {
    const flags = [
        "protectUninstall",
        "verifyStart",
        "verifyStop",
        "allowRestore",
        "restoreOnStartFailure",
    ];
    fields(value, [
        ...flags,
        "persistentPaths",
        "minimumFreeMiB",
        "minimumVersion",
    ]);
    if (
        flags.some(
            (key) => value[key] != null && typeof value[key] !== "boolean",
        )
    )
        invalid();
    const directories = value.persistentPaths ?? [];
    const space = value.minimumFreeMiB;
    const version = value.minimumVersion;
    if (
        !Array.isArray(directories) ||
        directories.length > 32 ||
        new Set(directories).size !== directories.length ||
        directories.some(
            (path) =>
                typeof path !== "string" ||
                path.length > 240 ||
                !path
                    .split("/")
                    .every((part: string) =>
                        /^[A-Za-z0-9_][A-Za-z0-9_.-]*$/.test(part),
                    ),
        ) ||
        (space != null &&
            (typeof space !== "number" ||
                !Number.isInteger(space) ||
                space < 1 ||
                space > 2147483647)) ||
        (version != null &&
            (typeof version !== "string" ||
                version.length > 240 ||
                !/^[0-9]+(?:[._-][0-9]+)+$/.test(version))) ||
        (value.protectUninstall && !directories.length) ||
        (value.allowRestore && !hasSnapshot) ||
        (!directories.length &&
            !version &&
            !space &&
            !flags.some((key) => value[key]))
    )
        invalid();
}

/** 自动恢复只能整体切换一个顶层数据目录。 */
export function supportsFailureRecovery(policy: UpgradePolicy): boolean {
    return (
        policy.paths.length === 1 &&
        /^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$/.test(policy.paths[0]) &&
        !policy.rules?.optionalPaths?.length &&
        !policy.rules?.scriptBackup &&
        !!policy.rules?.lifecycle?.allowRestore &&
        !!policy.rules?.lifecycle?.verifyStart
    );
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
            "lifecycle",
        ]);
        if (rules.lifecycle != null)
            validateLifecycle(
                rules.lifecycle,
                Array.isArray(value.paths) && value.paths.length > 0,
            );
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
    const policy = value as unknown as UpgradePolicy;
    if (
        policy.rules?.lifecycle?.restoreOnStartFailure &&
        !supportsFailureRecovery(policy)
    )
        invalid();
    return policy;
}

/** 只预览平台添加的脚本动作和资源访问，保留上游脚本原有权限。 */
export function lifecyclePreview(policy: UpgradePolicy, cleanup: boolean) {
    const rules = policy.rules ?? {};
    const config = rules.lifecycle ?? {};
    const hooks: { name: string; action: string }[] = [];
    const access = ["执行 Python 3 和原服务脚本"];
    const checks: string[] = [];
    if (rules.checkPorts?.length) {
        checks.push("TCP 端口 " + rules.checkPorts.join("、"));
        access.push("读取 /proc/net/tcp 和 tcp6");
    }
    if (rules.conflictPackages?.length) {
        checks.push("冲突套件 " + rules.conflictPackages.join("、"));
        access.push("查询 /var/packages 下的套件目录");
        if (rules.migrationMarker)
            access.push("检查迁移标记 " + rules.migrationMarker);
    }
    if (config.minimumFreeMiB) {
        checks.push("可用空间 ≥ " + config.minimumFreeMiB + " MiB");
        access.push("读取目标卷空间");
    }
    if (checks.length)
        hooks.push({
            name: "preinst",
            action: "检查" + checks.join("、") + "，通过后执行原脚本",
        });
    if (config.minimumVersion) checks.push("旧版 ≥ " + config.minimumVersion);
    if (config.persistentPaths?.length) {
        hooks.push({
            name: "postinst",
            action: "首次安装完成后创建缺失的持久化目录",
        });
        checks.push("目录 " + config.persistentPaths.join("、"));
        access.push("读写套件数据目录中的持久化路径");
    }
    const before = [];
    if (checks.length) before.push("检查" + checks.join("、"));
    if (policy.paths.length) {
        before.push("备份 " + policy.paths.join("、"));
        if (rules.optionalPaths?.length)
            before.push("可选 " + rules.optionalPaths.join("、"));
        access.push("读取备份范围，写入 .sspks-snapshots");
    }
    before.push("执行原脚本");
    if (rules.scriptBackup && cleanup) {
        before.push("登记原脚本新建或改写的副本");
        access.push("读取和清理指定的原脚本副本");
    }
    hooks.push({ name: "preupgrade", action: before.join("，") });
    const after = ["执行原脚本"];
    if (config.persistentPaths?.length) after.push("复核持久化目录");
    if (cleanup) after.push("写入待检查标记");
    access.push("更新套件目录中的待检查标记");
    hooks.push({ name: "postupgrade", action: after.join("，") });
    const service = ["保留原启停操作"];
    if (cleanup || config.verifyStart) {
        service.push(
            (config.verifyStart ? "每次启动后" : "升级后首次成功启动时") +
                "检查进程状态",
        );
        if (policy.healthPort) {
            service.push("检查 HTTP " + policy.healthPath);
            access.push(
                "访问本机 HTTP 端口 " +
                    policy.healthPort +
                    (rules.usePackagePort ? "（优先使用 DSM 分配端口）" : ""),
            );
        }
        if (cleanup && (policy.paths.length || rules.scriptBackup))
            service.push("通过后清理匹配的升级副本");
    }
    if (config.restoreOnStartFailure) {
        service.push(
            "升级后首次启动失败且确认已停止时，恢复 " +
                policy.paths[0] +
                "，保留失败现场并阻止再次启动，等待人工复核",
        );
        access.push("在同一卷上原子交换数据目录和快照恢复目录");
    }
    if (config.verifyStop) service.push("停止后核对 status 退出码为 3");
    hooks.push({ name: "start-stop-status", action: service.join("，") });
    if (config.protectUninstall)
        hooks.push({
            name: "preuninst",
            action: "持久化目录非空时阻止卸载，升级换包时跳过此检查",
        });
    if (config.allowRestore)
        hooks.push({
            name: "sspks-restore",
            action: "手动核验快照并恢复到独立目录，保留当前数据",
        });
    return { hooks, access };
}

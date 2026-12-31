import type {
    Channel,
    Change,
    ReleaseSelection,
    Subscription,
    ReleasePreview,
} from "../api/releaseChannels";
import type { AdminArtifact } from "../api/adminPackages";
import type { Device } from "../api/devices";

export const channels: Record<Channel, string> = {
    DEVELOPMENT: "开发版",
    TEST: "测试版",
    STABLE: "稳定版",
};
export const changeLabels: Record<Change, string> = {
    ASSIGN: "分配版本",
    PAUSE: "暂停供源",
    RESUME: "恢复供源",
    ROLLBACK: "回退供源",
    ROTATE: "重置地址",
    BIND: "绑定或更换证书",
    UNBIND: "解除证书绑定",
    REVOKE: "撤销订阅",
};
export const changeHints: Record<Change, string> = {
    ASSIGN: "首次分配会生成专属地址。已订阅的设备保留原地址，供给版本将切换为本次选择。",
    PAUSE: "暂停所选设备的套件目录和下载，退出当前灰度保护批次。恢复时可继续使用原地址。",
    RESUME: "重新开放所选订阅的目录和下载，平台会检查设备和套件是否仍然可用。",
    ROLLBACK: "切换到上次分配的渠道和版本。不会降级 NAS 上的应用或恢复数据库。",
    ROTATE: "立即作废旧地址。请在每台设备的套件中心替换为新地址。",
    BIND: "仅选择一台设备。绑定或更换证书后将轮换地址，每次请求都须同时提供设备客户端证书。",
    UNBIND: "仅选择一台设备。解除绑定后会轮换地址，持有新地址即可代表此设备请求套件。",
    REVOKE: "永久撤销所选设备的订阅地址。设备上的应用和数据保持原样。",
};
export function normalizeCertificate(value: string) {
    return value.replaceAll(":", "").trim().toLowerCase();
}

export function validProtection(selection: ReleaseSelection, count: number) {
    if (
        selection.action === "BIND" ||
        selection.action === "UNBIND" ||
        selection.certificateSha256
    ) {
        if (
            selection.groupNames.length ||
            count !== 1 ||
            selection.deviceIds.length !== 1
        )
            return false;
        if (
            selection.action !== "UNBIND" &&
            !/^[a-f0-9]{64}$/.test(selection.certificateSha256 ?? "")
        )
            return false;
    }
    if (selection.policy && selection.policy !== "OFF") {
        const threshold = selection.failureThreshold ?? 1;
        return (
            Number.isInteger(threshold) &&
            threshold >= 1 &&
            threshold <= Math.min(count, 512)
        );
    }
    return true;
}

export function protectionSummary(pin?: Subscription | null) {
    if (!pin) return "";
    const results: Record<string, string> = {
        PAUSED: "已自动暂停",
        ROLLED_BACK: "已自动回退",
        ROLLBACK_BLOCKED: "回退受阻，已暂停",
    };
    const feedback: Record<string, string> = {
        RUNNING: "目标版本运行中",
        STOPPED: "目标版本已停止",
        ACCEPTANCE_FAILED: "实机验收异常",
        STALE: "缺少近期快照",
        OTHER_VERSION: "安装版本不符",
        MISSING: "未检出套件",
    };
    const guard = pin.guard;
    const policy =
        pin.policy && pin.policy !== "OFF"
            ? `${guard?.threshold ?? pin.failureThreshold} 台异常自动${pin.policy === "PAUSE" ? "暂停" : "回退"}`
            : results[pin.lastAction ?? ""] || "手动处理";
    const threshold =
        guard && guard.threshold < pin.failureThreshold
            ? `（原设 ${pin.failureThreshold} 台）`
            : "";
    const summary = guard
        ? ` · ${feedback[guard.feedback] ?? "运行状态未知"} · 本批 ${guard.members} 台，${guard.failed} 台异常，${guard.unknown} 台缺反馈`
        : "";
    return (
        policy +
        threshold +
        summary +
        (pin.certificateSha256 ? " · 已绑定证书" : " · 仅订阅地址")
    );
}

export function choices(
    files: AdminArtifact[],
    packageId: string,
    channel: Channel,
) {
    return files.filter(
        (item) =>
            item.package_id === packageId &&
            (item.state === "PUBLISHED" ||
                (channel !== "STABLE" && item.state === "APPROVED")),
    );
}

export function offer(pin?: Subscription | null) {
    return pin
        ? [channels[pin.channel], pin.version, pin.paused ? "已暂停" : ""]
              .filter(Boolean)
              .join(" · ")
        : "无订阅";
}
// 同时勾选设备和所属组时，优先按组授权。设备离组后不能保留该组授予的地址。
export function releaseScope(
    devices: Device[],
    pins: ReadonlyMap<string, Subscription>,
    action: Change,
    selectedIds: string[],
    selectedGroups: string[],
) {
    const eligible =
        action === "ASSIGN" ? devices : devices.filter((d) => pins.has(d.id));
    const groups = new Set(eligible.map((d) => d.groupName).filter(Boolean));
    const groupNames = selectedGroups.filter((group) => groups.has(group));
    const selected = new Set(selectedIds);
    const deviceIds = eligible
        .filter((d) => selected.has(d.id) && !groupNames.includes(d.groupName))
        .map((d) => d.id);
    return { eligible, groupNames, deviceIds };
}
export function affectedDevices(
    devices: Device[],
    selection: ReleaseSelection,
) {
    const ids = new Set(selection.deviceIds);
    const groups = new Set(selection.groupNames.filter(Boolean));
    return devices.filter((d) => ids.has(d.id) || groups.has(d.groupName));
}

// 列表刷新前，服务端可能已经接收到新组员。只有已展示的目标与服务端预览完全相同才启用确认。
export function sameTargets(selected: Device[], preview: ReleasePreview) {
    const ids = new Set(selected.map((d) => d.id));
    return (
        ids.size > 0 &&
        ids.size === preview.devices.length &&
        preview.devices.every((row) => ids.delete(row.deviceId))
    );
}
export function readyToApply(selected: Device[], preview: ReleasePreview) {
    return (
        preview.canApply &&
        !!preview.fingerprint &&
        sameTargets(selected, preview) &&
        preview.devices.every((row) => !row.problem)
    );
}

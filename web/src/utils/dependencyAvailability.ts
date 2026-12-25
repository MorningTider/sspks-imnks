import type {
    DependencyAvailability,
    DependencyChoice,
} from "../api/dependencyAvailability";
import type { DeviceCandidate } from "../api/devices";

export type CandidateIdentity = Pick<
    DeviceCandidate,
    "artifactId" | "sha256" | "packageId" | "version"
>;

export function matchesCandidate(
    report: DependencyAvailability,
    deviceId: string,
    candidate: CandidateIdentity,
) {
    return (
        report.deviceId === deviceId &&
        report.artifactId === candidate.artifactId &&
        report.sha256 === candidate.sha256 &&
        report.packageId === candidate.packageId &&
        report.version === candidate.version
    );
}

export function dependencyConclusion(report: DependencyAvailability) {
    if (!report.canPublish) return "当前设备有依赖阻断";
    if (report.installationOrder.length) return "必需依赖可获取，需先安装";
    if (!report.items.length) return "未发现适用的运行依赖";
    return "当前设备未发现依赖阻断";
}

export function needsInstallation(item: DependencyChoice) {
    return (
        item.kind === "REQUIRED" &&
        item.verdict === "PASS" &&
        item.selectedSource != null &&
        item.selectedSource !== "INSTALLED"
    );
}

export function needsAttention(item: DependencyChoice) {
    return item.verdict !== "PASS" || needsInstallation(item);
}

export function choiceLabel(item: DependencyChoice) {
    if (item.verdict === "BLOCKED") return "阻断";
    if (item.verdict === "WARNING") return "提醒";
    if (item.kind === "CONFLICT") return "无冲突";
    if (needsInstallation(item)) return "需先安装";
    if (item.selectedSource === "INSTALLED") return "已满足";
    return "可获取";
}

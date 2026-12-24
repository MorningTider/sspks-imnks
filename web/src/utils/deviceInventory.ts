import type {
    DevicePackage,
    DeviceCandidate,
    PreflightReport,
} from "../api/devices";
export function matchInventory(
    packages: DevicePackage[],
    candidates: DeviceCandidate[],
    reports: PreflightReport[],
) {
    const installed = new Map(packages.map((p) => [p.packageId, p]));
    const offered = new Map(candidates.map((c) => [c.packageId, c]));
    const latest = new Map<string, PreflightReport>();
    for (const report of reports) {
        if (report.sha256 !== offered.get(report.packageId)?.sha256) continue;
        if (report.checkedAt > (latest.get(report.packageId)?.checkedAt ?? -1))
            latest.set(report.packageId, report);
    }
    return Array.from(
        new Set([...offered.keys(), ...installed.keys()]),
        (packageId) => {
            const current = installed.get(packageId),
                candidate = offered.get(packageId);
            return {
                packageId,
                name: current?.name || candidate?.name || packageId,
                current,
                candidate,
                report: latest.get(packageId),
            };
        },
    );
}
export function snapshotStale(
    last: number | null,
    status: string,
    now: number,
) {
    return (
        status !== "ONLINE" ||
        !last ||
        now - last > 5 * 60 * 1000 ||
        last > now + 60_000
    );
}

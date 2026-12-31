import {
    deviceCandidates,
    getDevice,
    type Device,
    type DeviceCandidate,
    type DevicePackage,
} from "../api/devices";
import { previewFeeds, type FeedPreview } from "../api/externalFeeds";
import { request } from "../api/request";
import { snapshotStale } from "./deviceInventory";
import { modelArchitecture } from "./dsmTarget";

export function inventoryProblem(device: Device) {
    if (!device.enabled) return "设备已停用，请选择其他设备。";
    const snapshot = device.snapshot;
    if (!snapshot?.packages)
        return "未采集到完整清单，请在「设备与验收 → 群晖服务器」同步。";
    if (!snapshot.packages.length)
        return "清单包含 0 个已安装套件，无需查询目录。";
    const arch = modelArchitecture(snapshot.model || "");
    if (!arch || arch !== snapshot.architecture?.toLowerCase())
        return "机型标识与芯片信息不完整或不匹配，请重新同步。";
    if (!/^7[.]\d{1,3}-\d{1,10}$/.test(snapshot.dsmVersion))
        return "聚合预览需要完整的 DSM 7 版本和构建号。";
    return "";
}

export function inventoryWarning(device: Device, now: number) {
    if (!device.lastSyncAt || device.lastSyncAt > now)
        return "清单采样时间缺失或异常";
    if (device.status !== "ONLINE") return "设备离线或状态未知";
    return snapshotStale(device.lastSyncAt, device.status, now)
        ? "清单已过期（超过 5 分钟）"
        : "";
}

// 沿用 SpkVersion 的数字段顺序，缺失段补零，无法排序时不推测升级关系。
function compareVersion(current: string, offered: string) {
    const numeric = /^\d+(?:[._-]\d+)+$/;
    if (!numeric.test(current) || !numeric.test(offered)) return "版本待核实";
    const left = current.split(/[._-]/),
        right = offered.split(/[._-]/);
    for (let index = 0; index < Math.max(left.length, right.length); index++) {
        const order = BigInt(right[index] ?? 0) - BigInt(left[index] ?? 0);
        if (order !== 0n) return order > 0n ? "目录较高" : "目录较低";
    }
    return "版本相同";
}

/** 读取工作台同源的正式目录，不携带管理员身份，也不外发设备的套件清单。 */
type CatalogEntry = { package: string; version: string; deppkgs?: string };
async function stableCatalog(target: NonNullable<Device["snapshot"]>) {
    const [major, minor, build] = target.dsmVersion.split(/[.-]/);
    const response = await fetch("/repository", {
        method: "POST",
        credentials: "omit",
        redirect: "error",
        cache: "no-store",
        body: new URLSearchParams({
            unique: target.model,
            arch: target.architecture,
            major,
            minor,
            build,
            language: "chs",
            package_update_channel: "stable",
        }),
    });
    if (!response.ok) throw new Error("正式目录请求失败，请检查 /repository。");
    const data = await response.json().catch(() => null);
    if (!Array.isArray(data?.packages))
        throw new Error("正式目录没有返回 DSM 套件列表。");
    const entries = new Map<string, CatalogEntry>();
    const nonempty = (field: unknown): field is string =>
        typeof field === "string" && field.trim().length > 0;
    for (const item of data.packages) {
        const digest = nonempty(item?.md5) ? item.md5 : item?.checksum;
        if (
            !nonempty(item?.package) ||
            !nonempty(item.version) ||
            !nonempty(item.link) ||
            !["number", "string"].includes(typeof item.size) ||
            !Number.isSafeInteger(Number(item.size)) ||
            Number(item.size) < 1 ||
            !nonempty(digest) ||
            !/^[a-f0-9]{32}$/i.test(digest)
        )
            throw new Error(
                "正式目录含不完整的套件条目，请核对版本、下载地址、大小和摘要。",
            );
        const id = item.package.toLowerCase();
        if (entries.has(id))
            throw new Error("正式目录含重复套件 ID，请复核来源优先级。");
        entries.set(id, {
            package: item.package,
            version: item.version,
            deppkgs:
                typeof item.deppkgs === "string" ? item.deppkgs : undefined,
        });
    }
    return entries;
}

export function matchCoverage(
    installed: DevicePackage[],
    published: DeviceCandidate[],
    preview: FeedPreview,
    catalog?: Map<string, CatalogEntry>,
) {
    const sources = new Map(preview.sources.map((s) => [s.id, s.outcome]));
    const partial = preview.sources.some((s) => s.outcome !== "LIVE");
    const offers = new Map<
        string,
        {
            packageId: string;
            version: string;
            source: string;
            sourceId?: string;
            outcome: "LOCAL" | "LIVE" | "FALLBACK";
        }
    >();
    for (const item of preview.entries) {
        const outcome = sources.get(item.sourceId);
        if (!outcome || outcome === "FAILED") continue;
        offers.set(item.packageId.toLowerCase(), {
            packageId: item.packageId,
            version: item.version,
            source: item.sourceName,
            sourceId: item.sourceId,
            outcome,
        });
    }
    for (const item of published) {
        offers.set(item.packageId.toLowerCase(), {
            packageId: item.packageId,
            version: item.version,
            source: "平台本地",
            outcome: "LOCAL",
        });
    }
    return installed.map(({ packageId, name, version }) => {
        const key = packageId.toLowerCase();
        const offer = offers.get(key);
        const actual = catalog?.get(key);
        const offeredId = catalog ? actual?.package : offer?.packageId;
        const offered = catalog ? actual?.version : offer?.version;
        const inconsistent =
            offeredId !== offer?.packageId || offered !== offer?.version;
        const result = inconsistent
            ? "正式目录与预览不一致"
            : !offered
              ? partial
                  ? "未查到，待复核"
                  : "未覆盖"
              : packageId !== offeredId
                ? "ID 大小写不同"
                : compareVersion(version, offered);
        return {
            packageId,
            name,
            version,
            offeredId,
            offered,
            source: inconsistent ? undefined : offer?.source,
            sourceId: inconsistent ? undefined : offer?.sourceId,
            outcome: inconsistent ? undefined : offer?.outcome,
            dependencies: actual?.deppkgs,
            result,
        };
    });
}

export async function checkFeedCoverage(device: Device) {
    const problem = inventoryProblem(device);
    const target = device.snapshot;
    if (problem || !target) throw new Error(problem);
    const settings = await request<{ publicBaseUrl: string }>(
        "/api/admin/platform/settings",
    );
    if (!settings?.publicBaseUrl?.trim())
        throw new Error("未配置套件源公开地址，正式目录不会提供套件。");
    const [published, preview, catalog] = await Promise.all([
        deviceCandidates(device.id),
        previewFeeds(target.dsmVersion, target.model),
        stableCatalog(target),
    ]);
    if (!preview) throw new Error("未收到聚合结果，请重试。");
    // 本地候选按设备 ID 取目标，聚合按机型取目标。查询期间切换机型时不能混用。
    const current = await getDevice(device.id);
    const snapshot = current.snapshot;
    if (
        current.id !== device.id ||
        !snapshot ||
        inventoryProblem(current) ||
        snapshot.model !== target.model ||
        snapshot.architecture !== target.architecture ||
        snapshot.dsmVersion !== target.dsmVersion
    ) {
        throw new Error("设备或清单目标已变化，请刷新设备列表后重新核对。");
    }
    const rows = matchCoverage(snapshot.packages, published, preview, catalog);
    return {
        device: current,
        checkedAt: Date.now(),
        catalogSize: catalog.size,
        sources: preview.sources.map((source) => {
            const hits = rows.filter((row) => row.sourceId === source.id);
            return {
                ...source,
                matched: hits.length,
                sameOrNewer: hits.filter(
                    (row) =>
                        row.result === "版本相同" || row.result === "目录较高",
                ).length,
            };
        }),
        rows,
    };
}

import type { AdminArtifact } from "../api/adminPackages";

export function formatFileSize(bytes: number) {
    const units = ["字节", "KiB", "MiB", "GiB", "TiB"];
    let unit = 0;
    while (bytes >= 1024 && unit < units.length - 1) {
        bytes /= 1024;
        unit++;
    }
    return (
        bytes.toLocaleString("zh-CN", { maximumFractionDigits: 2 }) +
        " " +
        units[unit]
    );
}

export function spkFileLabel(item: AdminArtifact) {
    if (item.state === "PURGED") return "SPK 0 字节";
    const size = formatFileSize(item.size_bytes);
    if (item.state === "UNLISTED") return "文件仍保留 · " + size;
    if (item.state === "PURGING" || item.state === "DELETING")
        return "原文件 " + size;
    return "SPK " + size;
}

export function versionSummary(item: AdminArtifact) {
    return `「${item.display_name}」（套件 ID ${item.package_id}）${item.version} · ${item.arch} · ${spkFileLabel(item)}`;
}

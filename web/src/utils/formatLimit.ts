export function formatLimit(bytes: number) {
    if (bytes < 0) return "无限制";
    const units = ["字节", "KiB", "MiB", "GiB", "TiB"];
    let unit = 0;
    let value = bytes;
    while (value >= 1024 && unit < units.length - 1) {
        value /= 1024;
        unit++;
    }
    return (
        value.toLocaleString("zh-CN", { maximumFractionDigits: 2 }) +
        " " +
        units[unit]
    );
}

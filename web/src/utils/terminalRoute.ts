// 独立标签页只接收设备标识。丢弃工作台原有的项目、审批等查询参数。
const prefix = "#admin/terminal/";

export function terminalHref(deviceId: string) {
    return "./" + prefix + encodeURIComponent(deviceId);
}

export function readTerminalId(hash: string) {
    if (!hash.startsWith(prefix)) return "";
    try {
        const id = decodeURIComponent(hash.slice(prefix.length));
        return /^[a-z0-9_+-][a-z0-9_.+-]{0,127}$/i.test(id) ? id : "";
    } catch {
        return "";
    }
}

export function isTerminalRoute(hash: string) {
    return hash.startsWith(prefix);
}

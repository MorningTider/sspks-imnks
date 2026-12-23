// 字段归属由表单能力决定，字典缺失时依然保护已有配置。
export function infoFieldOwner(key: string, attribution = false) {
    switch (key) {
        case "package":
        case "version":
        case "arch":
        case "os_min_ver":
        case "changelog":
            return "基础信息";
        case "install_dep_packages":
            return "从属套件";
        case "displayname":
        case "description":
        case "description_chs":
        case "adminport":
        case "adminprotocol":
        case "adminurl":
            return "显示信息与打开入口";
        case "maintainer":
        case "maintainer_url":
        case "distributor":
            return attribution ? "显示信息与打开入口" : "项目署名";
        case "distributor_url":
            return "平台生成";
        default:
            return undefined;
    }
}

export function fieldIsLinked(key: string, attribution = false) {
    const owner = infoFieldOwner(key, attribution);
    return !!owner && owner !== "平台生成" && owner !== "项目署名";
}

function fieldName(line: string) {
    return /^\s*([A-Za-z][A-Za-z0-9_]*)\s*=/.exec(line)?.[1];
}

// 与 Worker 的 sspks_upgrade.py 对应，未适配的套件不显示清理选项。
const upgradeScopes = new Map([
    ["EmbyServerSSPKS", "配置、媒体库数据和插件"],
    ["bookorbit-native", "服务配置文件（不含外部数据库）"],
    ["MoviePilot", "配置、内置数据库和插件"],
    ["siyuan-native", "工作空间、用户目录和访问码"],
    ["qBittorrent", "配置和下载任务数据"],
]);

export function upgradeBackupScope(packageId: string) {
    return upgradeScopes.get(packageId);
}

export function readInfoField(text: string, key: string) {
    const row = text
        .split(/\r?\n/)
        .filter((line) => fieldName(line) === key)
        .at(-1);
    return row ? parseInfoLine(row).value : "";
}

// 保留原行，只有用户编辑过的属性才重新生成。未识别的行也可以在表格里修正。
export function parseInfoLine(raw: string) {
    const row = raw.trim();
    if (!row || /^[#;]/.test(row)) return { raw, name: undefined, value: "" };
    const equals = row.indexOf("=");
    const name = equals < 0 ? row : row.slice(0, equals).trim();
    const literal = equals < 0 ? "" : row.slice(equals + 1).trim();
    return { raw, name, value: unquote(literal) };
}

function unquote(value: string) {
    if (value.startsWith('"') && value.endsWith('"'))
        return value.slice(1, -1).replace(/\\([\\"$`])/g, "$1");
    if (value.startsWith("'") && value.endsWith("'")) return value.slice(1, -1);
    return value;
}

export function formatInfoLine(key: string, value: string, original = "") {
    const escaped = value.replace(/[\\"$`]/g, "\\$&");
    const indent = original.match(/^[ \t]*/)?.[0] ?? "";
    return (
        indent +
        key +
        '="' +
        escaped +
        '"' +
        (original.endsWith("\r") ? "\r" : "")
    );
}

// 只更新表单对应的一行，保留原有的顺序、自定义参数和重复项。
export function writeInfoField(text: string, key: string, value: string) {
    const rows = text.split("\n");
    const index = rows.map(fieldName).lastIndexOf(key);
    if (index === -1) {
        if (!value) return text;
        const eol = text.includes("\r\n") ? "\r\n" : "\n";
        return (
            text +
            (text && !text.endsWith("\n") ? eol : "") +
            formatInfoLine(key, value) +
            eol
        );
    }
    if (!value) rows.splice(index, 1);
    else rows[index] = formatInfoLine(key, value, rows[index]);
    return rows.join("\n");
}

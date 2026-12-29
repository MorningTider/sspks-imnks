import composePolicy from "../../../server/src/main/resources/compose-policy.json" with { type: "json" };

export type InfoIssue = {
    line: number;
    severity: "error" | "warning";
    message: string;
    key?: string;
};

// 与 SpkInspector 一致，单引号内保留原文，双引号内只还原四种转义。
const lineBreak = /\r\n|[\r\n\v\f\x85\u2028\u2029]/;
const assignment = /^([A-Za-z][A-Za-z0-9_]*)[ \t]*=[ \t]*(["'])(.*)\2$/;
const supportedArch = /^(?!mips)[a-z0-9][a-z0-9_]{0,39}$/i;
const dependency = /^[A-Za-z0-9_.-]{1,128}(?:(?:<=|>=|[=<>])\d+(?:[.-]\d+)*)?$/;
const dependencyToken =
    /^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}(?:\s*(?:<=|>=|[=<>])\s*(\d+(?:[._-]\d+)*))?$/;
const dsmVersion = /^(\d+)\.(\d+)(?:\.\d+)?-(\d+)$/;
const numericVersion = /^\d+(?:[._-]\d+)+$/;

function parseInfo(text: string, issues?: InfoIssue[]) {
    const fields = new Map<string, { line: number; value: string }>();
    for (const [index, raw] of text.split(lineBreak).entries()) {
        const line = index + 1;
        const row = raw.trim();
        if (raw.includes("\0")) {
            issues?.push({
                line,
                severity: "error",
                message: "请删除空字符（NUL）。",
            });
            continue;
        }
        if (!row || row.startsWith("#") || row.startsWith(";")) continue;
        // BuildPackageInfo.withAttribution 会移除全部匹配的原行，再生成发布者主页。
        if (/^[ \t]*distributor_url[ \t]*=/.test(raw)) continue;
        const match = assignment.exec(row);
        if (!match) {
            issues?.push({
                line,
                severity: "error",
                key: /^([A-Za-z][A-Za-z0-9_]*)\s*=/.exec(row)?.[1],
                message: /^[A-Za-z][A-Za-z0-9_]*\s*=/.test(row)
                    ? "此项格式有误，请重新填写值，系统会自动添加引号。"
                    : "字段名须以英文字母开头，只能包含英文字母、数字和下划线。",
            });
            continue;
        }
        const [, key, quote, literal] = match;
        if (fields.has(key)) {
            issues?.push({
                line,
                key,
                severity: "error",
                message: `${key} 重复，请只保留一项。`,
            });
        }
        const value =
            quote === '"' ? literal.replace(/\\([\\"$`])/g, "$1") : literal;
        fields.set(key, { line, value });
    }
    return fields;
}

function isEarlier(left: string[], right: string[]) {
    for (let i = 0; i < Math.max(left.length, right.length); i++) {
        const difference = BigInt(left[i] ?? 0) - BigInt(right[i] ?? 0);
        if (difference !== 0n) return difference < 0n;
    }
    return false;
}

// 与后端 SpkDependency.parse 的套件 ID、数量和版本长度限制一致。
function validDependencyList(entries: string[]) {
    return (
        entries.length <= 128 &&
        entries.every((entry) => {
            const match = dependencyToken.exec(entry.trim());
            return match && (match[1]?.length ?? 0) <= 96;
        })
    );
}

// withAttribution 会先移除单个前导斜杠。查询串和片段允许方括号。
function validLaunchPath(path: string) {
    return (
        !path.startsWith("//") &&
        !path.includes("://") &&
        !/[\s\x00-\x1f\x7f-\x9f<>"{}|\\^`]|%(?![a-f\d]{2})|#.*#/i.test(path) &&
        !/[\[\]]/.test(path.split(/[?#]/, 1)[0])
    );
}

/** 静态检查打包草稿，升级提示仅供核对，不探测设备或应用归档。 */
export function checkPackageInfo(
    text: string,
    original = "",
    versionFromTag = false,
    compose = false,
): InfoIssue[] {
    if (text.length > 16384) {
        return [
            {
                line: text.slice(0, 16384).split(lineBreak).length,
                severity: "error",
                message: "INFO 最多填写 16384 个字符。",
            },
        ];
    }
    const issues: InfoIssue[] = [];
    const fields = parseInfo(text, issues);
    const previous = parseInfo(original);
    const value = (key: string) => fields.get(key)?.value ?? "";
    function report(
        key: string,
        message: string,
        severity: InfoIssue["severity"] = "error",
    ) {
        if (issues.some((issue) => issue.key === key)) return;
        issues.push({
            key,
            line: fields.get(key)?.line ?? 1,
            severity,
            message,
        });
    }

    const id = value("package");
    const oldId = previous.get("package")?.value;
    if (!/^[A-Za-z0-9_.-]{1,128}$/.test(id)) {
        report(
            "package",
            "package 必填，限 1 至 128 个英文字母、数字、点、下划线或短横线。",
        );
    } else if (oldId && oldId !== id) {
        report(
            "package",
            "package 已变更，DSM 无法直接升级原套件。",
            "warning",
        );
    }

    const version = value("version");
    const oldVersion = previous.get("version")?.value ?? "";
    if (!version.trim()) {
        report(
            "version",
            versionFromTag
                ? "启用标签版本后，草稿仍需填写 version。"
                : "请填写 version。",
        );
    } else if (
        !versionFromTag &&
        numericVersion.test(version) &&
        numericVersion.test(oldVersion) &&
        isEarlier(version.split(/[._-]/), oldVersion.split(/[._-]/))
    ) {
        report("version", "version 低于原修订，DSM 可能拒绝升级。", "warning");
    }
    if (
        !value("arch")
            .split(/\s+/)
            .every((arch) => supportedArch.test(arch))
    ) {
        report(
            "arch",
            "arch 需包含支持的架构，如 x86_64 或 armv8，多项用空格分隔。",
        );
    }
    if (!value("description").trim() && !value("description_chs").trim()) {
        report(
            fields.has("description_chs") ||
                issues.some((issue) => issue.key === "description_chs")
                ? "description_chs"
                : "description",
            "请填写 description 或 description_chs。",
        );
    }

    // DsmCompatibility 只比较主版本、次版本和构建号。
    const min = dsmVersion.exec(value("os_min_ver"))?.slice(1);
    const maximum = value("os_max_ver").trim();
    const max = dsmVersion.exec(maximum)?.slice(1);
    if (!min || isEarlier(min, ["7", "0", "40000"])) {
        report(
            "os_min_ver",
            "请填写不低于 7.0-40000 的 os_min_ver，须包含构建号。",
        );
    }
    if (maximum && (!max || (min && isEarlier(max, min)))) {
        report("os_max_ver", "os_max_ver 须包含构建号，且不低于 os_min_ver。");
    }

    const port = value("adminport");
    if (
        port &&
        (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535)
    ) {
        report("adminport", "adminport 需为 1 至 65535 的端口号。");
    } else if (port) {
        report(
            "adminport",
            `若旧进程仍监听 ${port}，DSM 升级预检可能报告端口冲突。请核对 adminport 和应用监听端口。`,
            "warning",
        );
    }
    const protocol = value("adminprotocol");
    if (protocol && !/^https?(?: https?)?$/.test(protocol)) {
        report(
            "adminprotocol",
            "adminprotocol 仅支持 http 或 https，两个协议用空格分隔。",
        );
    }
    if (!validLaunchPath(value("adminurl"))) {
        report("adminurl", "adminurl 请填写套件内页面路径，如 /login。");
    }
    const dependencies = value("install_dep_packages");
    const entries = dependencies ? dependencies.split(":") : [];
    if (entries.some((entry) => !dependency.test(entry))) {
        report(
            "install_dep_packages",
            "install_dep_packages 用英文冒号分隔，如 ffmpeg8>=8.0-1:Python3。",
        );
    } else if (compose) {
        const managers = entries.filter(
            (item) => item.split(/[=<>]/, 1)[0] === composePolicy.packageId,
        );
        const minimum = managers[0]?.split(">=")[1];
        if (!validDependencyList(entries)) {
            report(
                "install_dep_packages",
                "安装依赖最多 128 项。请核对套件 ID 和版本号，版本号最多 96 个字符。",
            );
        } else if (
            managers.length !== 1 ||
            !minimum ||
            isEarlier(minimum.split(/[.-]/), [composePolicy.minimumBuild])
        ) {
            report(
                "install_dep_packages",
                "请用 >= 声明一次 " +
                    composePolicy.packageId +
                    " 依赖，最低构建号不得低于 " +
                    composePolicy.minimumBuild +
                    "。",
            );
        }
    }
    const recommended = value("sspks_recommend_packages").trim();
    if (recommended && !validDependencyList(recommended.split(":"))) {
        report(
            "sspks_recommend_packages",
            "推荐依赖最多 128 项，用英文冒号分隔。请填写套件 ID，可附最多 96 个字符的数字版本条件。",
        );
    }
    const ui = value("dsmuidir");
    if (ui === "release/ui") {
        report(
            "dsmuidir",
            'dsmuidir="release/ui" 曾在 DS920+（DSM 7.4.1）预检失败。建议改为 "ui"，同步迁移界面文件，确保归档根目录有 ui/config。',
            "warning",
        );
    } else if (/^[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)+\/?$/.test(ui)) {
        report(
            "dsmuidir",
            "dsmuidir 使用多级目录，请在目标 DSM 上核对安装预检和界面入口。",
            "warning",
        );
    }
    const oldApp = previous.get("dsmappname")?.value;
    if (oldApp && value("dsmappname") !== oldApp) {
        report(
            "dsmappname",
            "dsmappname 已变更，请核对界面目录 config 中的应用标识。",
            "warning",
        );
    }
    return issues.sort((a, b) => a.line - b.line);
}

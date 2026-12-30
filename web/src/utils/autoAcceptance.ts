import type {
    AcceptanceEvidence,
    AcceptanceModule,
    AcceptancePolicy,
    AcceptanceService,
    AcceptancePhase,
    CheckStatus,
} from "../types/autoAcceptance";

export const moduleLabels: Record<AcceptanceModule, string> = {
    archive: "安装包结构",
    install: "候选包全新安装",
    uninstall: "候选包卸载",
    upgrade: "升级",
    backup: "备份恢复",
    process: "服务进程",
    restart: "重启",
    http: "HTTP 服务",
    tcp: "TCP 端口",
    files: "文件持久化",
    sqlite: "SQLite 数据",
    services: "依赖服务",
    api: "接口响应",
    business: "业务样本写入与读回",
};
export const serviceLabels: Record<AcceptanceService, string> = {
    postgres: "PostgreSQL",
    mysql: "MySQL",
    redis: "Redis",
    rabbitmq: "RabbitMQ",
};
export const phaseLabels: Record<AcceptancePhase, string> = {
    SEED: "升级前写入",
    VERIFY: "升级后读取",
    AFTER: "升级后写入",
    RESTART: "重启后核对",
    RESTORE: "恢复后核对",
};
export const statusLabels = {
    PREVIEW: "计划预览",
    RUNNING: "验收中",
    PASSED: "通过",
    FAILED: "失败",
    SKIPPED: "未执行",
    UNCOVERED: "未覆盖",
};
export const scopeLabels = {
    CROSS: "跨版本升级",
    REPLAY: "同版重放",
    STATIC: "静态检查",
};
export const aiLabels = {
    OFF: "未使用 AI",
    GENERATED: "AI 已生成场景",
    REUSED: "复用 AI 场景",
    UNAVAILABLE: "AI 服务不可用",
    REJECTED: "AI 场景未被采纳",
};

const evidenceLabels: Record<string, string> = {
    ...moduleLabels,
    ...serviceLabels,
    port: "应用端口",
    operation: "接口声明",
    resource: "业务资源接口",
    contract: "接口契约摘要",
    delivery: "随包迁移回执",
    language: "语言",
    framework: "框架",
    migration: "迁移脚本",
    lifecycle: "生命周期",
    test: "测试",
    dependency: "依赖",
    container: "容器",
    service: "服务版本",
    storage: "存储",
    data: "持久化路径",
    health: "健康检查路径",
    warning: "分析警告",
    extension: "附加业务检查",
    baseline: "旧版基线",
    history: "历史安装包",
    timeout: "验收超时",
    architecture: "目标架构",
    coverage: "必测项覆盖",
    runner: "隔离运行环境",
};

const serviceStages: Record<string, string> = {
    backup: "备份",
    restore: "恢复并读回",
    reset: "重置为空实例",
};

export function checkLabel(value: string) {
    if (value.startsWith("api.")) return "接口 · " + value.slice(4);
    const service = /^(dependency|services)\.([a-z]+)(?:\.([a-z]+))?$/.exec(
        value,
    );
    if (service && Object.hasOwn(serviceLabels, service[2])) {
        const name = serviceLabels[service[2] as AcceptanceService];
        const stage = service[3];
        if (service[1] === "dependency" && !stage) return name + " 依赖版本";
        if (service[1] === "services") {
            if (!stage) return name + " 实例读写";
            if (Object.hasOwn(serviceStages, stage))
                return name + " · " + serviceStages[stage];
        }
    }
    return Object.hasOwn(evidenceLabels, value) ? evidenceLabels[value] : value;
}

export function summarizeChecks(checks: AcceptanceEvidence["checks"]) {
    const counts: Record<CheckStatus, number> = {
        PASSED: 0,
        FAILED: 0,
        UNCOVERED: 0,
        SKIPPED: 0,
    };
    for (const item of checks) counts[item.status]++;
    return counts;
}

function record(value: unknown): value is Record<string, unknown> {
    return !!value && typeof value === "object" && !Array.isArray(value);
}

function strings(value: unknown): value is string[] {
    return (
        Array.isArray(value) &&
        value.every((item) => typeof item === "string" && item.trim())
    );
}

function validPolicy(value: unknown): value is AcceptancePolicy {
    if (!record(value)) return false;
    const fields: Record<keyof AcceptancePolicy, (entry: unknown) => boolean> =
        {
            mode: (entry) => entry === "AUTO" || entry === "REQUIRED",
            ai: (entry) => typeof entry === "boolean",
            aiProvider: (entry) => typeof entry === "string",
            requireBaseline: (entry) => typeof entry === "boolean",
            required: (entry) =>
                strings(entry) &&
                entry.every((name) => Object.hasOwn(moduleLabels, name)),
            port: (entry) => typeof entry === "number",
            startupSeconds: (entry) => typeof entry === "number",
            retries: (entry) => typeof entry === "number",
            healthPath: (entry) => typeof entry === "string",
            modules: (entry) =>
                Array.isArray(entry) &&
                entry.length > 0 &&
                entry.length <= 16 &&
                entry.every(
                    (item) =>
                        record(item) &&
                        typeof item.id === "string" &&
                        typeof item.revision === "number" &&
                        Number.isSafeInteger(item.revision) &&
                        item.revision > 0,
                ),
            dataPaths: strings,
            sqlitePaths: strings,
            entrypoint: strings,
            services: (entry) =>
                Array.isArray(entry) &&
                entry.every(
                    (item) =>
                        record(item) &&
                        typeof item.kind === "string" &&
                        Object.hasOwn(serviceLabels, item.kind) &&
                        typeof item.version === "string",
                ),
            checks: (entry) =>
                Array.isArray(entry) &&
                entry.every(
                    (item) =>
                        record(item) &&
                        typeof item.id === "string" &&
                        typeof item.phase === "string" &&
                        Object.hasOwn(phaseLabels, item.phase) &&
                        (item.method === undefined ||
                            (typeof item.method === "string" &&
                                [
                                    "GET",
                                    "POST",
                                    "PUT",
                                    "PATCH",
                                    "DELETE",
                                ].includes(item.method))) &&
                        (item.media === undefined ||
                            (typeof item.media === "string" &&
                                ["png", "jpeg", "mp4", "wav"].includes(
                                    item.media,
                                ))) &&
                        (item.status === undefined ||
                            typeof item.status === "number") &&
                        ["capture", "headers", "expect"].every(
                            (key) =>
                                item[key] === undefined || record(item[key]),
                        ) &&
                        typeof item.path === "string",
                ),
        };
    return Object.entries(value).every(
        ([key, entry]) =>
            Object.hasOwn(fields, key) &&
            fields[key as keyof AcceptancePolicy](entry),
    );
}

export function parsePolicy(text: string): AcceptancePolicy {
    let value: unknown;
    try {
        value = JSON.parse(text);
    } catch {
        throw new Error("策略 JSON 格式有误，请检查引号、逗号和括号。");
    }
    if (!validPolicy(value))
        throw new Error("请使用策略对象，检查字段名称、类型及服务和接口配置。");
    return value;
}

export function policyProblem(
    policy: AcceptancePolicy,
    providers: string[],
): string {
    if (
        policy.checks?.some(
            (item) =>
                item.media &&
                ((item.status ?? 200) >= 300 ||
                    (item.status ?? 200) < 200 ||
                    Object.keys(item.capture ?? {}).length ||
                    Object.keys(item.expect ?? {}).length),
        )
    )
        return "媒体检查需要成功响应，不能同时提取或断言 JSON 字段。";
    if (policy.ai && !providers.includes(policy.aiProvider || ""))
        return "请指定已启用的 AI 服务，或关闭 AI 场景生成。";
    if (
        policy.port != null &&
        (!Number.isInteger(policy.port) ||
            policy.port < 1 ||
            policy.port > 65535)
    )
        return "端口请输入 1 到 65535 之间的整数。";
    if (
        policy.startupSeconds != null &&
        (!Number.isInteger(policy.startupSeconds) ||
            policy.startupSeconds < 5 ||
            policy.startupSeconds > 120)
    )
        return "启动等待时间范围为 5 到 120 秒。";
    if (
        policy.retries != null &&
        (!Number.isInteger(policy.retries) ||
            policy.retries < 0 ||
            policy.retries > 2)
    )
        return "重试次数范围为 0 到 2 次。";
    if (policy.healthPath != null && !/^\/(?!\/)/.test(policy.healthPath))
        return "健康检查请填写本地路径，例如 /health。";
    if (
        policy.services &&
        new Set(policy.services.map((item) => item.kind)).size !==
            policy.services.length
    )
        return "每种依赖服务只能指定一个版本。";
    if ((policy.checks?.length || 0) > 32) return "最多可配置 32 个接口检查。";
    if ((policy.entrypoint?.length || 0) > 24)
        return "启动程序和参数最多填写 24 项。";
    for (const paths of [policy.dataPaths, policy.sqlitePaths]) {
        if (
            paths &&
            (paths.length > 16 || paths.length !== new Set(paths).size)
        )
            return "持久化路径和 SQLite 路径各最多 16 项，同类路径不能重复。";
    }
    if (
        policy.services?.some(
            (service) =>
                !/^[1-9][0-9]?(?:\.[0-9]{1,3}){0,2}$/.test(service.version),
        )
    )
        return "请填写依赖服务的数字版本，例如 16 或 8.0。";
    const names = new Set<string>();
    for (const check of policy.checks ?? []) {
        if (
            !/^[A-Za-z][A-Za-z0-9_-]{0,47}$/.test(check.id) ||
            names.has(check.id)
        )
            return "场景 ID 必须唯一，以字母开头，只能包含字母、数字、下划线和连字符，最长 48 位。";
        names.add(check.id);
        if (!/^\/(?!\/)/.test(check.path))
            return "接口路径请填写应用本地路径，例如 /api/items。";
        if (
            check.status != null &&
            (!Number.isInteger(check.status) ||
                check.status < 200 ||
                check.status > 599)
        )
            return "接口预期状态码范围为 200 到 599。";
    }
    return "";
}

export function adoptPlan(
    plan: AcceptancePolicy,
    current: AcceptancePolicy,
): AcceptancePolicy {
    // Project settings and mandatory gates always take precedence over suggestions.
    const next = { ...plan, ...current };
    if (plan.checks?.length)
        next.checks = [
            ...(current.checks || []),
            ...plan.checks.filter(
                (suggestion) =>
                    !current.checks?.some((item) => item.id === suggestion.id),
            ),
        ];
    delete next.aiProvider;
    if (current.aiProvider) next.aiProvider = current.aiProvider;
    next.ai = !!current.ai;
    return parsePolicy(JSON.stringify(next));
}

import type { Automation } from "../api/automation";

export const automationSections = {
    workers: "队列与执行额度",
    routes: "锁文件镜像与时限",
    publishing: "校验与发布保护",
    retention: "日志与归档保留期限",
    monitoring: "告警与通知重试",
    network: "服务连接与代理",
    discovery: "定时检查与发现",
    budgets: "AI 计费与预算",
    presets: "环境预设",
    catalogPolicy: "目录与上传设置",
} as const;

export type AutomationSection = keyof typeof automationSections;

function pick<T, K extends keyof T>(from: T, ...keys: K[]) {
    const picked = {} as Pick<T, K>;
    for (const key of keys) picked[key] = from[key];
    return picked;
}

// The API stores a single revision. A restore or save must not overwrite other sections.
export function mergeSection(
    current: Automation,
    edited: Automation,
    section: AutomationSection,
): Automation {
    const merged = {
        ...current,
        runtime: { ...current.runtime },
        services: { ...current.services },
    };
    if (edited.operations && current.operations) {
        const fields =
            section === "monitoring"
                ? pick(edited.operations, "warningPollMs", "webhookPollMs")
                : section === "publishing"
                  ? pick(edited.operations, "synologyDependenciesEnabled")
                  : section === "catalogPolicy"
                    ? pick(
                          edited.operations,
                          "toolchainCacheMinutes",
                          "toolchainOfflineHours",
                          "toolchainPublicEnabled",
                          "imageArchiveBytes",
                          "dependencyUploadBytes",
                      )
                    : {};
        merged.operations = { ...current.operations, ...fields };
    }
    switch (section) {
        case "workers":
            Object.assign(
                merged,
                pick(
                    edited,
                    "maxConcurrentBuilds",
                    "resourceScheduling",
                    "maxBuildsPerHost",
                    "cpuPressurePercent",
                    "memoryHeadroomMiB",
                    "dockerHeadroomMiB",
                    "queueMinutes",
                    "scheduleRetries",
                    "retryMinutes",
                    "transferAttempts",
                    "transferDelaySeconds",
                ),
            );
            Object.assign(
                merged.runtime,
                pick(
                    edited.runtime,
                    "buildSeconds",
                    "clientGiB",
                    "builderGiB",
                    "builderCpus",
                    "builderPids",
                    "containerPids",
                ),
            );
            break;
        case "routes":
            Object.assign(
                merged.runtime,
                pick(
                    edited.runtime,
                    "connectSeconds",
                    "readSeconds",
                    "fileSeconds",
                    "batchSeconds",
                    "routes",
                ),
            );
            break;
        case "publishing":
            merged.protectedIds = edited.protectedIds;
            Object.assign(
                merged.runtime,
                pick(edited.runtime, "publisher", "acceptanceFirmware"),
            );
            break;
        case "retention":
            Object.assign(
                merged.runtime,
                pick(edited.runtime, "logDays", "recoveryDays"),
            );
            break;
        case "monitoring":
            merged.runtime.warnings = edited.runtime.warnings;
            Object.assign(
                merged.services,
                pick(
                    edited.services,
                    "smtpConnect",
                    "smtpIo",
                    "webhookSeconds",
                    "maxDeliveries",
                    "firstDelay",
                    "laterDelay",
                ),
            );
            break;
        case "network":
            Object.assign(
                merged.services,
                pick(
                    edited.services,
                    "httpSeconds",
                    "mcpSeconds",
                    "catalogSeconds",
                    "packageSeconds",
                    "disabledHttp",
                    "gitProxy",
                    "githubProxy",
                    "githubTimeoutSeconds",
                    "githubFallbackProxies",
                    "toolchainProxy",
                    "imageMirror",
                    "dependencyProxy",
                    "externalProxy",
                ),
            );
            break;
        case "discovery":
            Object.assign(
                merged.services,
                pick(
                    edited.services,
                    "githubCredentialId",
                    "upstreamCron",
                    "catalogCron",
                    "zone",
                ),
            );
            break;
        case "budgets":
            Object.assign(
                merged.services,
                pick(edited.services, "rates", "budgets"),
            );
            break;
        case "presets":
            merged.environments = edited.environments;
    }
    return merged;
}

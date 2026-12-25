import type { Environment } from "./automation";
import { fixedImage } from "../utils/toolVersions";
import { request } from "./request";

export interface ToolRequirement {
    tool: string;
    constraint: string;
    evidence: string;
}
export type ToolchainPlatform = "linux/amd64" | "linux/arm64";
export interface ToolchainResolution {
    template: string;
    platform: ToolchainPlatform;
    image: string;
    lock: string | null;
    tag: string;
    versions: Record<string, string>;
    source: string;
    environment: Environment | null;
}

export async function resolveToolchain(
    template: string,
    platform: string,
    tools: ToolRequirement[],
) {
    const result = await request<ToolchainResolution>(
        "/api/admin/toolchains/resolve",
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ template, platform, tools }),
        },
    );
    if (
        !result ||
        result.template !== template ||
        !["linux/amd64", "linux/arm64"].includes(result.platform) ||
        (platform.startsWith("linux/") && result.platform !== platform) ||
        !fixedImage.test(result.image) ||
        (result.environment &&
            (result.environment.image !== result.image ||
                (result.environment.platform &&
                    result.environment.platform !== result.platform))) ||
        (!result.environment && !result.lock?.startsWith(result.platform + ";"))
    ) {
        throw new Error("工具链解析结果与当前构建目标不符，请重新分析。");
    }
    return result;
}

export interface ToolchainPin {
    revisionId: string;
    position: number;
    name: string;
    image: string;
    template: string;
    lock: string;
}

export interface ToolchainOverview {
    templates: string[];
    automaticTemplates: string[];
    registries: string[];
    locks: ToolchainPin[];
}

export function readToolchains() {
    return request<ToolchainOverview>("/api/admin/toolchains");
}

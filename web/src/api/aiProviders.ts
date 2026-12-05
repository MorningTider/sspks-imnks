import { request } from "./request";

export type AiProviderProtocol = "OPENAI_COMPATIBLE" | "ANTHROPIC_MESSAGES";

export interface AiProvider {
    name: string;
    baseUrl: string;
    model: string;
    timeoutSeconds: number;
    enabled: boolean;
    credentialConfigured: boolean;
    publicModelCatalog?: boolean;
    protocol: AiProviderProtocol;
}

export type AiProviderSettings = Pick<
    AiProvider,
    "baseUrl" | "model" | "timeoutSeconds" | "enabled" | "protocol"
> & { apiKey?: string };

interface ModelAvailability {
    model: string;
    available: boolean;
}

const path = "/api/admin/ai/providers";

export function listAiProviders() {
    return request<AiProvider[]>(path);
}

export function saveAiProvider(name: string, settings: AiProviderSettings) {
    return request<AiProvider>(path + "/" + encodeURIComponent(name), {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(settings),
    });
}

export function checkAiProvider(name: string) {
    return request<ModelAvailability>(
        path + "/" + encodeURIComponent(name) + "/check",
        { method: "POST" },
    );
}

export function checkAiJsonOutput(name: string) {
    return request<ModelAvailability>(
        path + "/" + encodeURIComponent(name) + "/check-json",
        { method: "POST" },
    );
}

export function checkAiToolCalls(name: string) {
    return request<ModelAvailability>(
        path + "/" + encodeURIComponent(name) + "/check-tools",
        { method: "POST" },
    );
}

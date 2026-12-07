import { request } from "./request";

export type AiProviderProtocol = "OPENAI_COMPATIBLE" | "ANTHROPIC_MESSAGES";

export interface AiProvider {
    name: string;
    baseUrl: string;
    model: string;
    models?: string[];
    timeoutSeconds: number;
    enabled: boolean;
    credentialConfigured: boolean;
    publicModelCatalog?: boolean;
    protocol: AiProviderProtocol;
}

export type AiProviderSettings = Pick<
    AiProvider,
    "baseUrl" | "model" | "timeoutSeconds" | "enabled" | "protocol"
> & { apiKey?: string; models?: string[] };

export interface AiModelOption {
    id: string;
    label: string | null;
    owner: string | null;
    contextLength: number | null;
}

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

export function refreshAiModels(
    configuration: Pick<
        AiProviderSettings,
        "baseUrl" | "protocol" | "timeoutSeconds" | "apiKey"
    > & { savedProvider?: string },
) {
    return request<AiModelOption[]>(path + "/models", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(configuration),
    });
}

export function deleteAiProvider(name: string) {
    return request(path + "/" + encodeURIComponent(name), { method: "DELETE" });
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

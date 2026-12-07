import { request } from "./request";
import type { WorkflowConfiguration } from "./upstreamWorkflow";
import type { ScriptRuntime } from "./scriptValidation";

const base = "/api/admin/ai";

export interface McpServer {
    name: string;
    endpoint: string;
    credentialConfigured: boolean;
    allowedTools: string[];
}
export interface McpTool {
    name: string;
    description: string;
}
export interface McpSettings {
    endpoint: string;
    token?: string;
    allowedTools: string[];
}
export interface AiSkill {
    name: string;
    instructions: string;
    builtIn: boolean;
}
export interface AiDraftRequest {
    projectId?: string;
    provider: string;
    model: string;
    prompt: string;
    runtime?: ScriptRuntime;
    context?: Record<string, unknown>;
    skills: string[];
    mcpServers: string[];
}
export interface ScriptDraft {
    code: string;
    toolsUsed: string[];
}
export interface CanvasDraft {
    configuration: WorkflowConfiguration | null;
    missing: string[];
    validationError: string | null;
    toolsUsed: string[];
}

function json<T>(path: string, method: "POST" | "PUT", body: unknown) {
    return request<T>(base + path, {
        method,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
    });
}

export function listMcpServers() {
    return request<McpServer[]>(base + "/mcp");
}
export function discoverMcpTools(name: string, settings: McpSettings) {
    return json<McpTool[]>(
        "/mcp/discover" + (name ? "?name=" + encodeURIComponent(name) : ""),
        "POST",
        settings,
    );
}
export function saveMcpServer(name: string, settings: McpSettings) {
    return json<McpServer>("/mcp/" + encodeURIComponent(name), "PUT", settings);
}
export function deleteMcpServer(name: string) {
    return request(base + "/mcp/" + encodeURIComponent(name), {
        method: "DELETE",
    });
}
export function listAiSkills() {
    return request<AiSkill[]>(base + "/skills");
}
export function saveAiSkill(name: string, instructions: string) {
    return json<AiSkill>("/skills/" + encodeURIComponent(name), "PUT", {
        instructions,
    });
}
export function deleteAiSkill(name: string) {
    return request(base + "/skills/" + encodeURIComponent(name), {
        method: "DELETE",
    });
}
export function generateScriptDraft(draft: AiDraftRequest) {
    return json<ScriptDraft>("/drafts/script", "POST", draft);
}
export function generateCanvasDraft(draft: AiDraftRequest) {
    return json<CanvasDraft>("/drafts/workflow", "POST", draft);
}

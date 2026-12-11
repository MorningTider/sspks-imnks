import { request } from "./request";

export interface McpAccessToken {
    id: string;
    name: string;
    projectId: string;
    triggerAllowed: boolean;
    issuedAt: number;
    expiresAt: number;
    revokedAt: number | null;
}

interface TokenSettings {
    name: string;
    projectId: string;
    triggerAllowed: boolean;
    expiresInDays: number;
}

interface IssuedToken {
    credential: McpAccessToken;
    token: string;
}

export const platformMcpPath = "/api/public/mcp";
const tokensPath = "/api/admin/mcp/tokens";

export function listMcpAccessTokens() {
    return request<McpAccessToken[]>(tokensPath);
}

export function issueMcpAccessToken(settings: TokenSettings) {
    return request<IssuedToken>(tokensPath, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(settings),
    });
}

export function revokeMcpAccessToken(id: string) {
    return request<void>(tokensPath + "/" + encodeURIComponent(id), {
        method: "DELETE",
    });
}

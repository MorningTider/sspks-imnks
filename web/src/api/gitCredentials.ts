import { request } from "./request";

export const GITHUB_API_ORIGIN = "https://api.github.com";
export const gitCredentialsUrl = "/api/admin/upstream/git-credentials";

export interface GitCredential {
    id: string;
    name: string;
    origin: string;
    username: string;
    enabled: boolean;
    githubApiBound: boolean;
}

interface GithubProbe {
    usernameMatches: boolean;
    limit: number | null;
    remaining: number | null;
    resetAt: number | null;
}

export async function listGitCredentials() {
    return (await request<GitCredential[]>(gitCredentialsUrl)) ?? [];
}

export function probeGithubCredential(id: string) {
    return request<GithubProbe>(
        gitCredentialsUrl + "/" + encodeURIComponent(id) + "/probe",
        { method: "POST" },
    );
}

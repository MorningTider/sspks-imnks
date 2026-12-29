import { request } from "./request";
import {
    analyzeCommit,
    latestBuildCandidate,
    type UpstreamProject,
} from "./buildTasks";

const path = "/api/admin/upstream/projects";
export interface MonitorDraft {
    name: string;
    repository: string;
    source: "RELEASE" | "LATEST_TAG" | "TAG" | "BRANCH";
    minute: number;
    prefix?: string;
    assetPattern?: string;
}

export function existingProjects() {
    return request<UpstreamProject[]>(path);
}

export function addMonitor(draft: MonitorDraft) {
    return request<UpstreamProject>(path + "/monitor", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(draft),
    });
}

export async function inspectMonitor(projectId: string) {
    const candidate = await latestBuildCandidate(projectId, true);
    if (!candidate?.commitSha) throw new Error("尚未检测到可用版本。");
    const report = await analyzeCommit<{
        commitSha: string;
        templates: string[];
        analysisTruncated?: boolean;
    }>(projectId, candidate.commitSha);
    return [
        candidate.ref,
        report.commitSha.slice(0, 10),
        report.templates.join("、") || "需手动选择模板",
        report.analysisTruncated ? "分析不完整" : "",
    ]
        .filter(Boolean)
        .join(" · ");
}

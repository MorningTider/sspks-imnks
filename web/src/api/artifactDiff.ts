import { request } from "./request";

export interface SpkEntry {
    type: "DIRECTORY" | "FILE" | "SYMLINK" | "HARDLINK";
    mode: string;
    uid: number;
    gid: number;
    size: number;
    sha256: string | null;
}

export interface SpkChange {
    path: string;
    group:
        | "SCRIPT"
        | "CONFIG"
        | "PRIVILEGE"
        | "DEPENDENCY"
        | "MENU"
        | "PAYLOAD"
        | "ARCHIVE";
    before: SpkEntry | null;
    after: SpkEntry | null;
}

export interface SpkDiff {
    baseSha256: string;
    currentSha256: string;
    changes: SpkChange[];
    changedInfoFields: string[];
    addedDependencies: string[];
    removedDependencies: string[];
    dependencyNamesComplete: boolean;
}

export async function getSpkDiff(
    baseId: string,
    currentId: string,
    signal: AbortSignal,
) {
    const query = new URLSearchParams({ base: baseId });
    const data = await request<SpkDiff>(
        "/api/admin/packages/" +
            encodeURIComponent(currentId) +
            "/diff?" +
            query,
        { signal },
    );
    if (!data) throw new Error("未取得对比结果，请重试。");
    return data;
}

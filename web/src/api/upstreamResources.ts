import { request } from "./request";

export const upstreamResourceTypes = {
    SOURCE_ARCHIVE: "Git 源码归档",
    RELEASE: "上游 Release 的 SPK",
    ARCHIVE: "HTTPS 应用归档",
    DIRECT: "HTTPS 直链 SPK",
    STORED_ARCHIVE: "平台已有归档",
    UPLOAD: "平台已有 SPK",
} as const;

export type UpstreamResourceType = keyof typeof upstreamResourceTypes;
export type UpstreamResourceLocation = Partial<
    Record<
        | "repository"
        | "commit"
        | "tag"
        | "tagPrefix"
        | "packageId"
        | "packageVersion"
        | "suffix"
        | "url"
        | "sha256"
        | "artifactId",
        string | null
    >
> & { trackLatest?: boolean | null };

export interface UpstreamResource {
    id: string;
    revisionId: string;
    revision: number;
    name: string;
    type: UpstreamResourceType;
    location: UpstreamResourceLocation;
    archived: boolean;
    updatedAt: number;
    tracking?: { checkedAt: number | null; error: string | null } | null;
}

interface ResourcePage {
    items: UpstreamResource[];
    total: number;
    page: number;
    pageSize: number;
}

interface ResourceDraft {
    name: string;
    type: UpstreamResourceType;
    location: UpstreamResourceLocation;
}

const path = "/api/admin/upstream/resources";

export function tracksRelease(resource: UpstreamResource) {
    return (
        resource.type === "RELEASE" && resource.location.trackLatest === true
    );
}

// 自动跟踪时由服务端解析标签、摘要和套件信息，切换模式时只发送当前输入。
function resourceInput({ type, location }: ResourceDraft) {
    if (type !== "RELEASE") return location;
    const { repository, suffix, tagPrefix, tag, sha256 } = location;
    return location.trackLatest
        ? {
              repository,
              suffix,
              trackLatest: true,
              tagPrefix: tagPrefix || null,
          }
        : { repository, suffix, tag, sha256 };
}

export function listUpstreamResources(
    page: number,
    keyword: string,
    type: string,
    archived: boolean,
) {
    const query = new URLSearchParams({
        page: String(page),
        pageSize: "20",
        archived: String(archived),
    });
    if (keyword) query.set("keyword", keyword);
    if (type) query.set("type", type);
    return request<ResourcePage>(path + "?" + query);
}

export function saveUpstreamResource(
    draft: ResourceDraft,
    current?: UpstreamResource,
) {
    const resourcePath = current
        ? path + "/" + encodeURIComponent(current.id)
        : path;
    return request<UpstreamResource>(resourcePath, {
        method: current ? "PUT" : "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            ...draft,
            location: resourceInput(draft),
            previousRevisionId: current?.revisionId,
        }),
    });
}

export function refreshUpstreamResource(resource: UpstreamResource) {
    const query = new URLSearchParams({ revision: resource.revisionId });
    return request<UpstreamResource>(
        path + "/" + encodeURIComponent(resource.id) + "/refresh?" + query,
        { method: "POST" },
    );
}

export function archiveUpstreamResource(resource: UpstreamResource) {
    const body = new URLSearchParams({ revision: resource.revisionId });
    return request<void>(
        path + "/" + encodeURIComponent(resource.id) + "/archive?" + body,
        { method: "POST" },
    );
}

export function deleteUpstreamResource(resource: UpstreamResource) {
    const query = new URLSearchParams({ revision: resource.revisionId });
    return request<void>(
        path + "/" + encodeURIComponent(resource.id) + "?" + query,
        { method: "DELETE" },
    );
}

export function upstreamResourceAddress(resource: UpstreamResource) {
    const location = resource.location;
    if (location.repository) {
        return [location.repository, location.tag ?? location.commit]
            .filter(Boolean)
            .join(" · ");
    }
    return location.url ?? location.artifactId ?? location.sha256 ?? "—";
}

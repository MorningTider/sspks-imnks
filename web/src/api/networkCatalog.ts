import { request } from "./request";

export interface NetworkMirror {
    id: string;
    host: string;
    authHost: string | null;
    cdnHost: string | null;
    fallbacks: string[];
}

export interface NetworkCatalog {
    revision: number;
    managed: boolean;
    registries: string[];
    mirrors: NetworkMirror[];
    proxies: { id: string; url: string }[];
}

const path = "/api/admin/platform/settings/network/catalog";

export function readNetworkCatalog() {
    return request<NetworkCatalog>(path);
}

export function saveNetworkCatalog(catalog: NetworkCatalog) {
    return request<NetworkCatalog>(path, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(catalog),
    });
}

import { request } from "./request";

interface OfferedPackage {
    artifactId: string;
    packageId: string;
    name: string;
    version: string;
    arch: string;
    state: string;
    sha256: string;
}

export interface PublicationTarget {
    deviceId: string;
    model: string;
    architecture: string;
    firmware: string;
}

interface DeviceTarget {
    deviceId: string;
    model: string;
    architecture: string;
    dsmVersion: string;
}
export interface SupplyPreview extends DeviceTarget {
    sampledAt: number;
    confirmation?: string | null;
    current: OfferedPackage | null;
    selected: OfferedPackage;
    compatible: boolean;
    compatibilityReason: string;
    after: OfferedPackage | null;
    globalRollbackAllowed: boolean;
    canRollback: boolean;
    rollbackReason: string;
    scope: string;
    affected: OfferedPackage[];
    devices: (DeviceTarget & {
        name: string;
        current: OfferedPackage | null;
        after: OfferedPackage | null;
    })[];
}
export interface AcceptanceSource extends DeviceTarget {
    artifactId: string;
    version: string;
    expiresAt: string | number;
    url: string | null;
}

function address(id: string, packageId: string) {
    return (
        "/api/admin/repository/devices/" +
        encodeURIComponent(id) +
        "/packages/" +
        encodeURIComponent(packageId) +
        "/acceptance"
    );
}
export const sourceStatus = (id: string, packageId: string) =>
    request<AcceptanceSource>(address(id, packageId));
export const setDeviceSource = (
    id: string,
    packageId: string,
    artifactId: string,
    create: boolean,
) =>
    request<AcceptanceSource>(address(id, packageId), {
        method: "PUT",
        body: new URLSearchParams({ artifactId, create: String(create) }),
    });
export const revokeDeviceSource = (id: string, packageId: string) =>
    request<void>(address(id, packageId), { method: "DELETE" });
export const supplyPreview = (id: string, artifactId: string) =>
    request<SupplyPreview>(
        "/api/admin/devices/" +
            encodeURIComponent(id) +
            "/supply-preview/" +
            encodeURIComponent(artifactId) +
            "?deviceTarget=true",
    );
export const rollbackSupply = (
    id: string,
    artifactId: string,
    confirmation: string,
) =>
    request<void>(
        "/api/admin/devices/" +
            encodeURIComponent(id) +
            "/supply-rollback/" +
            encodeURIComponent(artifactId),
        { method: "POST", body: new URLSearchParams({ confirmation }) },
    );

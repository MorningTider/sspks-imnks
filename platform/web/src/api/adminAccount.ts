import { request } from "./request";

export function changeAdminPassword(
    currentPassword: string,
    newPassword: string,
) {
    return request<void>("/api/admin/password", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ currentPassword, newPassword }),
    });
}

export function getAdminSetup() {
    return request<{ registrationAvailable: boolean }>(
        "/api/public/admin-setup",
    );
}

export function registerAccount(
    username: string,
    password: string,
    token: string,
) {
    return request<void>("/api/public/register", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password, token }),
    });
}

export function logoutAccount() {
    return request<void>("/api/logout", { method: "POST" });
}

export interface AccountAuditEvent {
    id: string;
    username: string | null;
    action: string;
    occurredAt: number;
}

export function getAccountAudit() {
    return request<AccountAuditEvent[]>("/api/admin/account/audit");
}

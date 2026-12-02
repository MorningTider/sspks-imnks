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

export function registerAdmin(
    username: string,
    password: string,
    token: string,
) {
    return request<void>("/api/public/admin-setup", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ username, password, token }),
    });
}

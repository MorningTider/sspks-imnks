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

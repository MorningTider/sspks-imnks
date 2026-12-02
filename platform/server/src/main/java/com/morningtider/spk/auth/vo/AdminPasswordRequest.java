package com.morningtider.spk.auth.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 仅用于接收管理员修改密码的请求。
 */
public record AdminPasswordRequest(
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    String currentPassword,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String newPassword
) {
    @Override
    public String toString() {
        return "AdminPasswordRequest";
    }
}

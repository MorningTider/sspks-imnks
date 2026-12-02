package com.morningtider.spk.auth.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 首次注册管理员的凭证输入。
 */
public record AdminRegistrationRequest(
    String username,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String token
) {
    @Override
    public String toString() {
        return "AdminRegistrationRequest";
    }
}

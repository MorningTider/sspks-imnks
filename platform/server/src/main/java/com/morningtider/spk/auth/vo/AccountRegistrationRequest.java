package com.morningtider.spk.auth.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 注册用户的凭证输入。
 */
public record AccountRegistrationRequest(
    String username,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String token
) {
    @Override
    public String toString() {
        return "AccountRegistrationRequest";
    }
}

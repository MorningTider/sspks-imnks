package com.morningtider.spk.upstream.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 保存 Git 凭证的请求。更新时可省略秘密以保留现有值。
 */
public record GitCredentialRequest(String name,
    String origin,
    String username,
    boolean enabled,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String secret) {
    @Override
    public String toString() {
        return "GitCredentialRequest";
    }
}

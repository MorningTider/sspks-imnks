package com.morningtider.spk.platform.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 单独修改目标凭证，避免令牌出现在策略修订中。
 */
public record MirrorRequest(@NotBlank @Size(max = 255) String origin,
    @Pattern(regexp = "[a-f0-9-]{36}") String version,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Size(max = 2048)
    @Pattern(regexp = "[A-Za-z0-9._~+/-]+=*")
    String token,
    boolean clearToken) {
    @Override
    public String toString() {
        return "MirrorRequest[origin=" + origin + "]";
    }
}

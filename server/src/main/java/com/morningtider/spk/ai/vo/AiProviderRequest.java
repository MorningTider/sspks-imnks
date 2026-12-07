package com.morningtider.spk.ai.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * 管理员提交的 AI 服务配置。
 */
public record AiProviderRequest(String baseUrl,
    String model,
    Integer timeoutSeconds,
    Boolean enabled,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String apiKey,
    String protocol,
    List<String> models) {
    @Override
    public String toString() {
        return "AiProviderRequest";
    }
}

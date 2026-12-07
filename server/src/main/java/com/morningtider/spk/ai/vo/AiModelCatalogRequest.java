package com.morningtider.spk.ai.vo;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 刷新草稿服务模型目录，密钥只用于本次请求。 */
public record AiModelCatalogRequest(String savedProvider,
    String baseUrl,
    String protocol,
    Integer timeoutSeconds,
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String apiKey) {
    @Override
    public String toString() {
        return "AiModelCatalogRequest";
    }
}

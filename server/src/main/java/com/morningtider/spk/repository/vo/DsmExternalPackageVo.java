package com.morningtider.spk.repository.vo;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 经准入检查的第三方公开条目。序列化时沿用原字段、类型和扩展信息，不写入工作台来源名。
 */
public record DsmExternalPackageVo(@JsonValue JsonNode original) implements DsmRepositoryVo.Entry {
    @Override
    public String packageId() {
        return original.path("package").textValue();
    }

    @Override
    public String version() {
        return original.path("version").asText();
    }
}

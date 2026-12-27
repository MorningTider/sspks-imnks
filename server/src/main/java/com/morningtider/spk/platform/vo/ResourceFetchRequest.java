package com.morningtider.spk.platform.vo;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * 接受只含本级覆盖字段的对象，禁止字符串或小数被静默转换为数值。
 */
public record ResourceFetchRequest(@NotNull @Valid ResourceFetchSettings settings) {
    private static final JsonMapper STRICT = JsonMapper.builder()
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES)
        .build();

    /**
     * 保持请求体为扁平配置对象，空对象表示恢复继承。
     *
     * @param input 本次保存的覆盖字段
     * @return 可校验的请求
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ResourceFetchRequest parse(ObjectNode input) {
        return new ResourceFetchRequest(STRICT.convertValue(input, ResourceFetchSettings.class));
    }
}

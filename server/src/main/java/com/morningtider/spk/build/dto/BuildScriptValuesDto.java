package com.morningtider.spk.build.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/**
 * 脚本执行所需的固定值，以及本次执行必须产生的输出声明。
 */
public record BuildScriptValuesDto(Map<String, JsonNode> inputs,
    List<Port> outputs) {
    /** 一个有类型的命名输出。 */
    public record Port(String name, ValueType type) {}

    /** 脚本节点处理的结构化输入和输出类型。 */
    public enum ValueType {
        STRING,
        NUMBER,
        BOOLEAN,
        JSON,
        RELEASE,
        ARCHIVE,
        SOURCE_ARCHIVE;

        /** 标记只能由平台节点产生的值，脚本可以读其元数据。 */
        public boolean reference() {
            return this == RELEASE || this == ARCHIVE || this == SOURCE_ARCHIVE;
        }

        /**
         * 校验 JSON 文档中实际出现的值。
         *
         * @param value JSON 值
         * @return 类型是否匹配，缺失值不匹配
         */
        public boolean accepts(JsonNode value) {
            return (value != null &&
                !value.isMissingNode() &&
                switch (this) {
                    case STRING -> value.isTextual();
                    case NUMBER -> value.isNumber() &&
                        Double.isFinite(value.doubleValue());
                    case BOOLEAN -> value.isBoolean();
                    case JSON -> true;
                    case RELEASE -> value.isObject() &&
                        value.path("repository").isTextual() &&
                        value.path("candidate").path("assets").isArray();
                    case ARCHIVE, SOURCE_ARCHIVE -> value.isObject() &&
                        value
                            .path("sha256")
                            .asText("")
                            .matches("[a-f0-9]{64}") &&
                        value.path("size").isIntegralNumber() &&
                        value.path("size").canConvertToLong() &&
                        value.path("size").longValue() > 0;
                });
        }
    }
}

package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 节点库中的名称和可复制到项目的脚本配置。
 */
public record UpstreamWorkflowNodeTemplateDto(String id,
    String name,
    BuildScriptDto script,
    Contract contract) {
    /** 节点可复制的端口、默认值和文件声明。 */
    public record Contract(List<Port> inputs,
        List<Port> outputs,
        Map<String, JsonNode> defaults,
        List<String> fileInputs,
        boolean fileOutput,
        @JsonInclude(JsonInclude.Include.NON_NULL) Onboarding onboarding) {
        public Contract {
            inputs = inputs == null ? List.of() : inputs;
            outputs = outputs == null ? List.of() : outputs;
            defaults = defaults == null ? Map.of() : defaults;
            fileInputs = fileInputs == null ? List.of() : fileInputs;
        }
    }

    /**
     * 管理员为同类仓库声明的原生应用接入方式，文件路径相对于脚本工作目录。
     */
    public record Onboarding(List<String> matchFiles,
        String architecture,
        String artifactPath,
        String startCommand,
        String dataDirectory,
        String readyCommand,
        @JsonDeserialize(using = ServicePort.class) Integer port,
        String dependencyArchiveSha256) {
        public Onboarding {
            dataDirectory =
                dataDirectory == null || dataDirectory.isBlank()
                    ? "data"
                    : dataDirectory.strip();
            if (readyCommand != null && readyCommand.isBlank()) readyCommand =
                null;
            if (dependencyArchiveSha256 != null &&
                dependencyArchiveSha256.isBlank()) dependencyArchiveSha256 = null;
        }
    }

    /**
     * 端口必须是整数，避免小数被截断后分配到其他服务端口。
     */
    public static final class ServicePort extends JsonDeserializer<Integer> {

        @Override
        public Integer deserialize(JsonParser parser,
            DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class,
                    "服务端口必须为整数");
            }
            return parser.getIntValue();
        }
    }
}

package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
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
        boolean fileOutput) {
        public Contract {
            inputs = inputs == null ? List.of() : inputs;
            outputs = outputs == null ? List.of() : outputs;
            defaults = defaults == null ? Map.of() : defaults;
            fileInputs = fileInputs == null ? List.of() : fileInputs;
        }
    }
}

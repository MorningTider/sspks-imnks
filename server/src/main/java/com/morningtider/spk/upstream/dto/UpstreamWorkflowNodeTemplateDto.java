package com.morningtider.spk.upstream.dto;

import com.morningtider.spk.build.dto.BuildScriptDto;

/**
 * 节点库中的名称和可复制到项目的脚本配置。
 */
public record UpstreamWorkflowNodeTemplateDto(String id,
    String name,
    BuildScriptDto script) {}

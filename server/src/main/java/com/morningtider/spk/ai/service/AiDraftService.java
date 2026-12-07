package com.morningtider.spk.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import java.util.List;

/** 根据工作台上可用的上下文生成待审阅的草稿。 */
public interface AiDraftService {
    record Request(String projectId,
        String provider,
        String model,
        String prompt,
        String runtime,
        JsonNode context,
        List<String> skills,
        List<String> mcpServers) {}

    record Script(String code, List<String> toolsUsed) {}

    record Workflow(UpstreamWorkflowDto configuration,
        List<String> missing,
        String validationError,
        List<String> toolsUsed) {}

    /** 生成并检查脚本语法。 */
    Script script(Request request);

    /** 生成并预检画布草稿。 */
    Workflow workflow(Request request);
}

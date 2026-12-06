package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;

/**
 * 通过部署环境提供的目标发送 HTTP 请求。
 */
public record UpstreamWorkflowActionDto(String target,
    Method method,
    String path,
    JsonNode body,
    ValueBinding input) {
    public UpstreamWorkflowActionDto {
        if (body != null && body.isNull()) body = null;
    }

    public enum Method {
        GET,
        POST,
        PUT,
        PATCH,
        DELETE,
    }
}

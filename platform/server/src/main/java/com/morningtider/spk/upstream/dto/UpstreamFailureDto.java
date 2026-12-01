package com.morningtider.spk.upstream.dto;

/**
 * 可展示的上游失败记录。
 */
public record UpstreamFailureDto(
    String id,
    String errorCode,
    String message,
    String occurredAt
) {}

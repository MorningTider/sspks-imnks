package com.morningtider.spk.ai.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;

/**
 * 已有人工审批和成功隔离试构建证据的历史变更。仅用于同输入的重新验证。
 */
public record AiReusableRepairDto(String id,
    String failedTask,
    String replayId,
    String originalRevisionId,
    String stage,
    String commitSha,
    String image,
    String platform,
    String approvedBy,
    String digest,
    @JsonRawValue String changes) {}

package com.morningtider.spk.ai.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;

/**
 * 一次 AI 修复建议及相对原修订的改动。
 */
public record AiRecipeRepairRecordDto(String id,
    String originalRevisionId,
    long startedAt,
    String status,
    @JsonRawValue String changes,
    String replayId,
    String revisionId,
    String replayState,
    String failureStage,
    String digest,
    String requestedBy,
    String approvedBy,
    String gitBinding,
    String reusedFrom) {}

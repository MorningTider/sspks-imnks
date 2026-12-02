package com.morningtider.spk.build.dto;

/**
 * 构建尝试的阶段和从领取任务起经过的毫秒数。
 */
public record BuildAttemptPhaseDto(String attemptId,
    int position,
    String stage,
    long elapsedMillis,
    String finishedAt) {}

package com.morningtider.spk.build.dto;

/**
 * 某次构建尝试的单阶段时序、配置名称和执行结果。
 */
public record BuildAttemptPhaseDetailDto(String attemptId,
    int position,
    String stage,
    long elapsedMillis,
    String finishedAt,
    String name,
    String executor,
    Long durationMillis,
    String state,
    Long queueMillis) {}

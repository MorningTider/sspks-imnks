package com.morningtider.spk.build.vo;

/**
 * 构建阶段的开始偏移、耗时和执行结果。
 */
public record BuildAttemptPhaseVo(String attemptId,
    int position,
    String stage,
    long elapsedMillis,
    String finishedAt,
    String name,
    String executor,
    Long durationMillis,
    String state) {}

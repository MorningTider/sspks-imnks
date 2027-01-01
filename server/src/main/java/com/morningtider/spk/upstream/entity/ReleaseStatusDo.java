package com.morningtider.spk.upstream.entity;

/**
 * 最新有效观测与历史最高发行内容。每次同标签内容改变产生独立的重发批次。
 */
public record ReleaseStatusDo(String projectId,
    String currentRef,
    String highestRef,
    String identityKey,
    String highestKey,
    String generation,
    boolean reissue,
    String status,
    String reason,
    Long checkedAt) {}

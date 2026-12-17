package com.morningtider.spk.build.dto;

/** 构建尝试的实际领取时间及排队毫秒数。 */
public record BuildClaimTimingDto(long claimedAt,
    long queueMillis,
    String workerName,
    Long policyRevision,
    Integer buildSeconds,
    Long hardUntil,
    String gitPolicy) {}

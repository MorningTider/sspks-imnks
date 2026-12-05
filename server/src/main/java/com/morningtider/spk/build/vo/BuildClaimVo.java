package com.morningtider.spk.build.vo;

/**
 * 领取任务接口返回的任务与临时租约。
 */
public record BuildClaimVo(BuildTaskVo task,
    String leaseId,
    long leaseUntil,
    BuildPipelineVo pipeline,
    String packageVersion,
    boolean heartbeat,
    String packageIcon,
    boolean nativePackageRequired) {}

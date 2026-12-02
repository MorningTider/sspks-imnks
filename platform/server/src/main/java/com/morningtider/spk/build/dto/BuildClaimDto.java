package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.vo.BuildPipelineVo;

/**
 * Worker 执行任务所需的固定输入及本次租约。
 */
public record BuildClaimDto(BuildTaskDto task,
    String leaseId,
    long leaseUntil,
    BuildPipelineVo pipeline) {}

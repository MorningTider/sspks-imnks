package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildClaimTimingDto;
import com.morningtider.spk.build.dto.BuildRecoveryDto;
import com.morningtider.spk.build.dto.BuildTestReportDto;

/**
 * 管理端构建状态和当前步骤。
 */
public record BuildProgressVo(BuildTaskVo task,
    String phase,
    String phaseName,
    String logTail,
    BuildClaimTimingDto claim,
    BuildTestReportDto projectTests,
    String failureReason,
    BuildRecoveryDto recovery) {}

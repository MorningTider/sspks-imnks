package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy.ExecutionBudget;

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
    boolean nativePackageRequired,
    BuildScriptDto script,
    BuildScriptFilesDto scriptFiles,
    BuildScriptValuesDto scriptValues,
    String sourceArchive,
    boolean applicationOnly,
    String applicationArchive,
    GitFetchSettings gitFetchSettings,
    ExecutionBudget executionBudget) {}

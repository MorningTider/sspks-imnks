package com.morningtider.spk.build.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildReleaseAssetDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy.ExecutionBudget;
import java.util.List;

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
    List<BuildReleaseAssetDto> releaseAssets,
    GitFetchSettings gitFetchSettings,
    ResourceFetchSettings resourceFetchSettings,
    ExecutionBudget executionBudget,
    ManagedAcceptance managedAcceptance,
    DependencySources dependencySources,
    BuildEnvironmentPlan environmentPlan,
    @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean executionPermit,
    @JsonInclude(JsonInclude.Include.NON_DEFAULT) int executionReserveMiB) {}

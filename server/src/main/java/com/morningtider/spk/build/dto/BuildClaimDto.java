package com.morningtider.spk.build.dto;

import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy.ExecutionBudget;
import java.util.List;

/**
 * Worker 执行任务所需的固定输入及本次租约。
 */
public record BuildClaimDto(BuildTaskDto task,
    String leaseId,
    long leaseUntil,
    BuildPipelineDto pipeline,
    String packageVersion,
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
    BuildEnvironmentPlan environmentPlan) {
    public static final String SOURCE_ARCHIVE_INPUT = "sourceArchive";
    public static final String APPLICATION_BUILD = "@application-build";
    public static final String APPLICATION_INPUT = "@application-input";
    public static final String APPLICATION_OUTPUT = "@application-output";
}

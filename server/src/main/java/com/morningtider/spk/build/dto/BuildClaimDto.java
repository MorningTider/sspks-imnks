package com.morningtider.spk.build.dto;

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
    String sourceArchive) {
    public static final String SOURCE_ARCHIVE_INPUT = "sourceArchive";
}

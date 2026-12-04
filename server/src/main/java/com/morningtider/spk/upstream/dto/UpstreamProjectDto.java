package com.morningtider.spk.upstream.dto;

/**
 * 仓库地址和可复用的版本来源参数。
 */
public record UpstreamProjectDto(String id,
    String name,
    String repository,
    String source,
    String refName,
    String fallbackBranch,
    String credentialId,
    String deploymentPolicy,
    Boolean includePrereleases,
    String releaseTagPrefix,
    String releaseAssetSuffix,
    ProjectPackageMetadata packageMetadata) {}

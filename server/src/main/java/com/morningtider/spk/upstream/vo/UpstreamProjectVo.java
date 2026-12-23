package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;

/**
 * 管理员可保存并复用的上游项目配置。
 */
public record UpstreamProjectVo(String id,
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
    ProjectPackageMetadata packageMetadata,
    String parentId,
    String parentName,
    String githubCredentialId) {
    /**
     * 转换业务层项目配置。
     *
     * @param project 项目配置
     * @return 管理端响应
     */
    public static UpstreamProjectVo from(UpstreamProjectDto project) {
        return new UpstreamProjectVo(project.id(),
            project.name(),
            project.repository(),
            project.source(),
            project.refName(),
            project.fallbackBranch(),
            project.credentialId(),
            project.deploymentPolicy(),
            project.includePrereleases(),
            project.releaseTagPrefix(),
            project.releaseAssetSuffix(),
            project.packageMetadata(),
            project.parentId(),
            project.parentName(),
            project.githubCredentialId());
    }

    /**
     * 转换管理员提交的项目配置。
     *
     * @return 待保存配置
     */
    public UpstreamProjectDto toDraft() {
        return new UpstreamProjectDto(null,
            name,
            repository,
            source,
            refName,
            fallbackBranch,
            credentialId,
            deploymentPolicy,
            includePrereleases,
            releaseTagPrefix,
            releaseAssetSuffix,
            packageMetadata,
            parentId,
            null,
            githubCredentialId);
    }
}

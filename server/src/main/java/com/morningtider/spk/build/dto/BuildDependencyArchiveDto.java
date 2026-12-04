package com.morningtider.spk.build.dto;

import java.time.Instant;
import java.util.List;

/**
 * 离线构建依赖归档的存储信息。
 */
public record BuildDependencyArchiveDto(String sha256,
    long size,
    Instant importedAt) {
    /**
     * 可用状态、上传限制及近期归档。
     */
    public record Settings(boolean enabled,
        long maxUploadBytes,
        List<BuildDependencyArchiveDto> archives,
        List<Mirror> mirrors,
        boolean proxyEnabled) {}

    /**
     * 可用镜像的公开来源与认证状态。
     */
    public record Mirror(String origin, boolean authenticated) {}
}

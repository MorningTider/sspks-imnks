package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import java.time.Instant;
import java.util.List;

/**
 * 管理台展示的离线依赖归档。
 */
public record BuildDependencyArchiveVo(String sha256,
    long size,
    Instant importedAt) {
    /**
     * 转换为管理端可展示的归档信息。
     *
     * @param archive 已导入的归档
     * @return 摘要、大小及导入时间
     */
    public static BuildDependencyArchiveVo from(BuildDependencyArchiveDto archive) {
        return new BuildDependencyArchiveVo(archive.sha256(),
            archive.size(),
            archive.importedAt());
    }

    /**
     * 导入入口的启用状态、大小限制及近期归档。
     */
    public record Settings(boolean enabled,
        long maxUploadBytes,
        List<BuildDependencyArchiveVo> archives,
        List<Mirror> mirrors,
        boolean proxyEnabled) {}

    /**
     * 可用镜像的公开来源与认证状态。
     */
    public record Mirror(String origin, boolean authenticated) {}

    /**
     * 管理员要从镜像预取的归档及其预期摘要。
     */
    public record MirrorRequest(String url, String sha256) {}
}

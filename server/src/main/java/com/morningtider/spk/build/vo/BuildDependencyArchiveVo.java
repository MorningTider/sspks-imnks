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
        List<BuildDependencyArchiveVo> archives) {}
}

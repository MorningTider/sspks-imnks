package com.morningtider.spk.source.vo;

import com.morningtider.spk.source.dto.ExternalPackageDto;

/**
 * 管理端预览的第三方套件条目。
 */
public record ExternalPackageVo(
    String packageId,
    String version,
    String displayName,
    String downloadUrl,
    Long size,
    String md5
) {
    /**
     * 映射第三方套件目录条目。
     *
     * @param item 套件目录条目
     * @return 管理端预览条目
     */
    public static ExternalPackageVo from(ExternalPackageDto item) {
        return new ExternalPackageVo(
            item.packageId(),
            item.version(),
            item.displayName(),
            item.downloadUrl(),
            item.size(),
            item.md5()
        );
    }
}

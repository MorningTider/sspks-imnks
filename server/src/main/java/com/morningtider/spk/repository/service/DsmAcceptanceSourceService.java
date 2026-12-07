package com.morningtider.spk.repository.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import java.nio.file.Path;
import java.time.Instant;

/**
 * 管理指定安装包的限时 DSM 验收地址。
 */
public interface DsmAcceptanceSourceService {
    /**
     * 返回一套件当前有效的验收版本。查询时不返回访问凭据。
     */
    Selection status(String packageId);

    /**
     * 选择验收产物，生成新地址或沿用当前地址。
     */
    Selection select(String packageId, String artifactId, boolean create);

    /**
     * 撤销此套件的验收源及其下载。
     */
    void revoke(String packageId);

    /**
     * 返回验收地址绑定的兼容目录。
     */
    DsmRepositoryVo catalog(String token, String firmware, String language);

    /**
     * 读取与验收地址和安装包标识匹配的产物。
     */
    Download download(String token, String artifactId);

    /**
     * 管理端看到的验收版本及有效期。新地址仅在创建时返回。
     */
    record Selection(String artifactId,
        String version,
        Instant expiresAt,
        String url) {}

    /**
     * 验收地址当前允许下载的已校验产物。
     */
    record Download(SpkArtifactDto artifact, Path file) {}
}

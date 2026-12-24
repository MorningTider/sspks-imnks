package com.morningtider.spk.repository.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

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
     * 查询已登记的设备验收源，设备标识为空时列出该套件在所有设备上的来源。
     *
     * @param packageId 套件标识
     * @param deviceId 可选设备标识
     * @return 有效的设备验收源，不含访问地址
     */
    List<Selection> deviceSources(String packageId, String deviceId);

    /**
     * 为已同步设备选择制品。切换制品保持原有地址和到期时间。
     *
     * @param deviceId 设备标识
     * @param packageId 套件标识
     * @param artifactId 制品标识
     * @param create 是否新签发地址
     * @return 绑定的目标和制品，地址仅签发时返回
     */
    Selection selectDevice(String deviceId,
        String packageId,
        String artifactId,
        boolean create);

    /** 撤销单台设备与套件关联的令牌。 */
    void revokeDevice(String deviceId, String packageId);

    /**
     * 返回验收地址绑定的兼容目录。
     */
    DsmRepositoryVo catalog(String token,
        String firmware,
        String language,
        DsmTarget target);

    /**
     * 读取与验收地址和安装包标识匹配的产物。
     */
    Download download(String token, String artifactId, RequestTarget request);

    /**
     * 下载或图标请求可不带 DSM 参数。显式提交的参数必须与令牌的目标一致。
     */
    record RequestTarget(String unique,
        String arch,
        String major,
        String minor,
        String build) {
        private boolean matches(String supplied, String expected) {
            return supplied == null || supplied.equalsIgnoreCase(expected);
        }

        /** 核对来自 DSM 的可选参数。 */
        public boolean accepts(String model,
            String architecture,
            String firmware) {
            String[] parts = firmware.split("[.-]");
            return (parts.length == 3 &&
                matches(unique, model) &&
                matches(arch, architecture) &&
                matches(major, parts[0]) &&
                matches(minor, parts[1]) &&
                matches(build, parts[2]));
        }
    }

    /**
     * 管理端看到的验收版本及有效期。新地址仅在创建时返回。
     */
    record Selection(String artifactId,
        String version,
        Instant expiresAt,
        String url,
        String deviceId,
        String model,
        String architecture,
        String dsmVersion) {}

    /**
     * 验收地址当前允许下载的已校验产物。
     */
    record Download(SpkArtifactDto artifact, Path file) {}
}

package com.morningtider.spk.repository.vo;

import com.morningtider.spk.repository.service.DsmAcceptanceSourceService.Selection;
import java.time.Instant;

/**
 * 设备验收源的当前目标和版本。明文访问地址仅在创建时返回。
 */
public record DsmDeviceAcceptanceSourceVo(String deviceId,
    String model,
    String architecture,
    String dsmVersion,
    String artifactId,
    String version,
    Instant expiresAt,
    String url) {
    /**
     * 映射设备验收源，省略令牌摘要和设备连接信息。
     *
     * @param selection 设备验收源
     * @return 工作台展示字段
     */
    public static DsmDeviceAcceptanceSourceVo from(Selection selection) {
        return new DsmDeviceAcceptanceSourceVo(selection.deviceId(),
            selection.model(),
            selection.architecture(),
            selection.dsmVersion(),
            selection.artifactId(),
            selection.version(),
            selection.expiresAt(),
            selection.url());
    }
}

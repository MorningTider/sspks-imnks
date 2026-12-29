package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.PublicationTargetDto;

/** 规则保存时确认的设备快照字段，无主机、用户或凭据。 */
public record PublicationTargetVo(String deviceId,
    String model,
    String architecture,
    String firmware) {
    /** 旧版仅提供固件，不生成设备绑定。 */
    public static PublicationTargetDto toDto(PublicationTargetVo target) {
        return target == null
            ? null
            : new PublicationTargetDto(target.deviceId(),
                  target.model(),
                  target.architecture(),
                  target.firmware());
    }

    /** 返回原先确认的快照条件，方便核对设备变更。 */
    public static PublicationTargetVo from(PublicationTargetDto target) {
        return target == null
            ? null
            : new PublicationTargetVo(target.deviceId(),
                  target.model(),
                  target.architecture(),
                  target.firmware());
    }
}

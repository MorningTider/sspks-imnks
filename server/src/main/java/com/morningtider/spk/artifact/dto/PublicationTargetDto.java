package com.morningtider.spk.artifact.dto;

import com.morningtider.spk.artifact.support.DsmTarget;

/** 管理员确认的设备身份和发布条件。周期采样时间不作为永久绑定条件。 */
public record PublicationTargetDto(String deviceId,
    String model,
    String architecture,
    String firmware) {
    /** 解析目标，同时检查机型与芯片代号一致。 */
    public DsmTarget machine() {
        return DsmTarget.device(model, architecture);
    }
}

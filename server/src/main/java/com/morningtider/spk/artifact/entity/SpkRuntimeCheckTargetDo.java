package com.morningtider.spk.artifact.entity;

import lombok.Data;

/**
 * 验收时采集到的设备与套件状态。设备删除、重命名或再次采集不影响历史证据。
 */
@Data
public class SpkRuntimeCheckTargetDo {

    private String deviceId;
    private String model;
    private String architecture;
    private Long sampledAt;
    private String installedVersion;
    private String packageStatus;
    private String channel;
}

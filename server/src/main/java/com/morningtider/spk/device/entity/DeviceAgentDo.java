package com.morningtider.spk.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * Agent 绑定及独立上报状态。只保存随机凭证的摘要。
 */
@Getter
@Setter
@TableName("spk_device_agents")
public class DeviceAgentDo {

    @TableId(type = IdType.INPUT)
    private String deviceId;

    private String pairDigest;
    private Long expiresAt;
    private String tokenDigest;
    private Long pairedAt;
    private Long rotatedAt;
    private Long lastSeenAt;
    private String capabilities;
    private Long snapshotAt;
    private String snapshotJson;
}

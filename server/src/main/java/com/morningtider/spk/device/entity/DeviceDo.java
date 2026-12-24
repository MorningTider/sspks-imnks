package com.morningtider.spk.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 已保存的设备连接和最后一次完整的只读快照。
 */
@Getter
@Setter
@TableName("spk_devices")
public class DeviceDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String name;
    private String environment;
    private String groupName;
    private String host;
    private String fallbackHost;
    private int port;
    private String username;
    private String authType;
    private int timeoutSeconds;
    private boolean enabled;
    private int syncMinutes;
    private String ciphertext;
    private String fingerprint;
    private Long lastSyncAt;
    private Long lastAttemptAt;
    private String error;
    private String connectedHost;
    private Long elapsedMs;
    private String snapshotJson;
    private long revision;
}

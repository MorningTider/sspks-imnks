package com.morningtider.spk.acceptance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 单台设备的一次操作。状态变化不修改冻结的设备、策略、文件摘要和批次规模。
 */
@Getter
@Setter
@TableName("spk_acceptance_tasks")
public class AcceptanceTaskDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String projectId;
    private String runId;
    private String nodeId;
    private String artifactId;
    private String packageId;
    private String version;
    private String sha256;
    private String deviceId;
    private String deviceName;
    private String host;
    private String model;
    private String architecture;
    private String dsmVersion;
    private String installedVersion;
    private String state;
    private String message;
    private String actor;
    private long createdAt;
    private Long authorizedAt;
    private Long startedAt;
    private Long completedAt;
    private long deadline;
    private long revision;
    private String policyJson;
    private String checksJson;
    private String deviceKey;
    private String identityHash;
    private int targetCount;
    private int cancelRequested;
}

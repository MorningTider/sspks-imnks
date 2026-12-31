package com.morningtider.spk.build.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 构建任务的当前状态及提交时固定的输入。
 */
@Data
@TableName("spk_build_tasks")
public class BuildTaskDo {

    @TableId
    private String id;

    private String projectId;
    private String repository;
    private String source;
    private String refName;
    private String commitSha;
    private String image;
    private String state;
    private String queuedAt;
    private Long leaseUntil;
    private String leaseId;
    private String artifactId;
    private Boolean automaticTask;
    private Boolean httpsGitRequired;
    private String gitCredentialId;

    private String recipeSha256;

    @TableField(exist = false)
    private String failureStage;

    /** 上次领取在执行前资源不足时的宿主，仅用于本次重新排队的短暂避让。 */
    @TableField(exist = false)
    private String resourcePressureHost;

    private String pipelineRevisionId;

    private String packageVersion;

    @TableField(exist = false)
    private String applicationVersion;

    @TableField(exist = false)
    private String artifactVersion;

    @TableField(exist = false)
    private Long heartbeatAt;

    @TableField(exist = false)
    private String actualImageId;

    @TableField(exist = false)
    private String targetPlatform = "linux/amd64";

    @TableField(exist = false)
    private String actualImagePlatform;

    @TableField(exist = false)
    private boolean scriptRepairable;

    @TableField(exist = false)
    private boolean replay;
}

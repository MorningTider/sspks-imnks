package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 更新流程运行中的固定输入、产物和进度。
 */
@Data
@TableName("upstream_workflow_runs")
public class UpstreamWorkflowRunDo {

    @TableId
    private String id;

    private String projectId;
    private String revision;
    private String stepsJson;
    private String candidateJson;
    private String state;
    private int nextStep;
    private String artifactId;
    private String buildId;
    private String message;
    private long createdAt;
    private long availableAt;

    @TableField(exist = false)
    private String outcomeJson;

    @TableField(exist = false)
    private String previousSource;

    @TableField(exist = false)
    private String spkVersion;

    @TableField(exist = false)
    private String projectName;

    @TableField(exist = false)
    private Long cancelRequestedAt;

    @TableField(exist = false)
    private Long cancelledAt;

    @TableField(exist = false)
    private Long startedAt;

    @TableField(exist = false)
    private Long completedAt;

    @TableField(exist = false)
    private Long activeSince;

    @TableField(exist = false)
    private Long activeMs;

    @TableField(exist = false)
    private Long approvalSince;

    @TableField(exist = false)
    private Long approvalMs;
}

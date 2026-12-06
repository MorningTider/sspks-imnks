package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 流水线的日历规则与下一次触发时间。
 */
@Data
@TableName("upstream_workflow_schedules")
public class UpstreamWorkflowScheduleDo {

    @TableId
    private String projectId;

    private String ruleJson;
    private long nextCheckAt;
}

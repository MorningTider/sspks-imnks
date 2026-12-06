package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 项目保存的更新流水线配置。
 */
@Data
@TableName("upstream_workflows")
public class UpstreamWorkflowDo {

    @TableId
    private String projectId;

    private boolean scheduled;
    private String revision;
    private String stepsJson;
}

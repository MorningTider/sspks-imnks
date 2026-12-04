package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 项目的上游检测失败记录。
 */
@Data
@TableName("upstream_check_failures")
public class UpstreamFailureDo {

    @TableId
    private String id;

    private String projectId;
    private String errorCode;
    private String message;
    private Long occurredAt;
}

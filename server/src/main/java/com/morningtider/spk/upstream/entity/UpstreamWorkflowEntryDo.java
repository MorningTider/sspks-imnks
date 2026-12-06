package com.morningtider.spk.upstream.entity;

import lombok.Data;

/**
 * 触发节点的持久化规则和领取时间。
 */
@Data
public class UpstreamWorkflowEntryDo {

    private String projectId;
    private String id;
    private String ruleJson;
    private Long nextAt;
    private Long lastCheckedAt;
}

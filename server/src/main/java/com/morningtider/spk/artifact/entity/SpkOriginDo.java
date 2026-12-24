package com.morningtider.spk.artifact.entity;

import lombok.Data;

/**
 * 将不可变的运行证据与制品一起入库。项目清除历史后保留原始快照。
 */
@Data
public class SpkOriginDo {

    private String artifactId;
    private boolean initial;
    private String kind;
    private String triggerKind;
    private String projectId;
    private String revision;
    private String runId;
    private String buildRevisionId;
    private String taskId;
    private String sourceRef;
    private long recordedAt;
}

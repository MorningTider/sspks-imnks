package com.morningtider.spk.artifact.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 已生效的安装包发布状态变更记录。
 */
@Data
@TableName("spk_publication_events")
public class SpkPublicationEventDo {

    @TableId
    private String id;

    private String artifactId;
    private String previousState;
    private String newState;
    private String actor;
    private String occurredAt;
}

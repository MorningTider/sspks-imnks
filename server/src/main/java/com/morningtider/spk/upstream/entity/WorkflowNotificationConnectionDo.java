package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 流水线通知连接及其加密凭证。 */
@Data
@TableName("upstream_workflow_notification_connections")
public class WorkflowNotificationConnectionDo {

    @TableId
    private String id;

    private String name;
    private String channel;
    private String address;
    private String corporation;
    private Integer agentId;
    private String encryptedSecret;
}

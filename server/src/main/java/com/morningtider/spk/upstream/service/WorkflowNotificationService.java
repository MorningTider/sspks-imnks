package com.morningtider.spk.upstream.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import java.util.List;

/** 配置通知连接并通过选定渠道投递流水线消息。 */
public interface WorkflowNotificationService {
    /** 查询不包含凭证的连接。 */
    List<WorkflowNotificationConnectionDto> list();

    /** 保存连接和可选的新凭证。 */
    WorkflowNotificationConnectionDto save(String id,
        WorkflowNotificationConnectionDto request);

    /** 检查每项投递的连接、收件人及模板。 */
    void validate(List<Notification> items);

    /** 投递一项通知，并按供应商响应判定是否成功。 */
    boolean send(Notification item, ObjectNode event, String idempotencyKey);
}

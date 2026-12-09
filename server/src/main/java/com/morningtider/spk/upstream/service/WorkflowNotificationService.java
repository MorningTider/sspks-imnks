package com.morningtider.spk.upstream.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.WorkflowNotificationConnectionDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationDeliveryDto;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult.Code;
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

    /** 投递并返回可展示的诊断。 */
    default Code sendWithResult(Notification item,
        ObjectNode event,
        String idempotencyKey) {
        return send(item, event, idempotencyKey)
            ? Code.ACCEPTED
            : Code.DELIVERY_FAILED;
    }

    /** 向已有连接发送一条明确标记的测试消息。 */
    WorkflowNotificationResult test(String id, String recipient);

    /** 读取流程失败通知设置。 */
    List<Notification> configuration(String projectId);

    /** 保存流程失败通知设置。 */
    void configure(String projectId, List<Notification> items);

    /** 在流程状态事务中登记需要异步发送的通知。 */
    void enqueue(String runId,
        String eventType,
        String eventKey,
        List<Notification> items,
        ObjectNode event);

    /** 查询某次运行的自动通知投递情况。 */
    List<WorkflowNotificationDeliveryDto> history(String runId);

    /** 重发某次运行的单条失败通知，可更新本次收件人。 */
    void retry(String runId, String deliveryId, String recipient);

    /** 执行一条持久化通知。 */
    void deliverNext();
}

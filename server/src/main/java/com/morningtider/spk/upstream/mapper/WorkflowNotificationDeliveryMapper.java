package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.entity.WorkflowNotificationDeliveryDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存流程通知偏好并领取待投递消息。
 */
@Mapper
public interface WorkflowNotificationDeliveryMapper {
    /** 读取流程终态失败的发送配置。 */
    String configuration(@Param("project") String project);

    /** 保存流程终态失败的发送配置。 */
    void saveConfiguration(@Param("project") String project,
        @Param("json") String json);

    /** 在写入执行状态的事务中注册投递。 */
    void enqueue(WorkflowNotificationDeliveryDo delivery);

    /** 读取一次运行的各渠道投递状态。 */
    List<WorkflowNotificationDeliveryDo> history(@Param("run") String run);

    /** 读取同一次运行中可重发的失败条目。 */
    WorkflowNotificationDeliveryDo failed(@Param("run") String run,
        @Param("id") String id);

    /** 原子把选中的失败条目放回队列并保留累计尝试数。 */
    int requeue(@Param("run") String run,
        @Param("id") String id,
        @Param("payload") String payload,
        @Param("attempts") int attempts,
        @Param("now") long now);

    /** 为一次手工重发允许一次新的领取。 */
    void allowRetry(@Param("id") String id, @Param("limit") int limit);

    /** 查询一个待投递或租约过期的通知。 */
    WorkflowNotificationDeliveryDo next(@Param("now") long now);

    /** 领取通知，将本次尝试计入记录。 */
    int claim(@Param("id") String id,
        @Param("now") long now,
        @Param("until") long until);

    /** 记录投递结果或下一次重试。 */
    int finish(@Param("id") String id,
        @Param("until") long until,
        @Param("state") String state,
        @Param("available") long available,
        @Param("now") long now);

    /** 保存最近一次尝试的诊断分类。 */
    void saveDiagnostic(@Param("id") String id, @Param("code") String code);

    /** 结束达到重试上限后租约过期的投递。 */
    void expire(@Param("now") long now);
}

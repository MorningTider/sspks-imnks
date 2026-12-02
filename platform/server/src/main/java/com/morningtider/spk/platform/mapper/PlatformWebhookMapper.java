package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.dto.PlatformWebhookStatusDto;
import com.morningtider.spk.platform.entity.PlatformWebhookDeliveryDo;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 管理 Webhook 投递队列。
 */
@Mapper
public interface PlatformWebhookMapper {
    /**
     * 将新事件加入当前接收方的队列。
     *
     * @param id 事件标识
     * @param destination 目标地址摘要
     * @param category 事件分类
     * @param payload 事件 JSON
     * @param now 当前时间
     */
    void enqueue(@Param("id") String id,
        @Param("destination") String destination,
        @Param("category") String category,
        @Param("payload") String payload,
        @Param("now") long now);

    /**
     * 列出有待投递的通知。
     *
     * @param destination 目标地址摘要
     * @param now 当前时间
     * @param categories 当前订阅类别
     * @return 本轮候选通知
     */
    List<PlatformWebhookDeliveryDo> due(@Param("destination") String destination,
        @Param("now") long now,
        @Param("categories") Set<String> categories);

    /**
     * 查询此接收方最近的投递摘要。
     *
     * @param destination 接收地址摘要
     * @return 最近一百条投递记录
     */
    List<PlatformWebhookStatusDto.Delivery> recent(@Param("destination") String destination);

    /**
     * 领取一条到期通知。
     *
     * @param id 事件标识
     * @param claim 领取标识
     * @param now 当前时间
     * @return 受影响行数
     */
    int claim(@Param("id") String id,
        @Param("claim") String claim,
        @Param("now") long now);

    /**
     * 完成投递或等待重试。
     *
     * @param id 事件标识
     * @param claim 领取标识
     * @param state 投递状态
     * @param status 远端 HTTP 状态或零
     * @param next 下次执行时间
     */
    void finish(@Param("id") String id,
        @Param("claim") String claim,
        @Param("state") String state,
        @Param("status") int status,
        @Param("next") long next);
}

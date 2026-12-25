package com.morningtider.spk.feedhealth.mapper;

import com.morningtider.spk.feedhealth.entity.FeedHealthDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 按聚合修订与巡检修订管理租约，网络请求全程在事务之外执行。
 */
@Mapper
public interface FeedHealthMapper {
    /**
     * 只读取仍适用于当前聚合规则的巡检。
     *
     * @param id 来源标识
     * @return 巡检记录，无适用计划时为空
     */
    FeedHealthDo current(@Param("id") String id);

    /**
     * 保存当前修订，切换型号或来源修订时清空已过期证据。
     *
     * @param row 新配置
     * @param expected 原巡检修订
     * @param now 当前毫秒时间戳
     * @return 成功写入的记录数
     */
    int configure(@Param("row") FeedHealthDo row,
        @Param("expected") String expected,
        @Param("now") long now);

    /**
     * 在同一事务保存完整下载限额。
     *
     * @param row 已更新的计划
     */
    void saveBudget(FeedHealthDo row);

    /**
     * 将过期任务重新分配，限制手动连续请求。
     *
     * @param row 当前配置快照
     * @param token 本轮租约
     * @param now 当前毫秒时间戳
     * @param manual 是否由管理员发起
     * @return 成功分配的记录数
     */
    int claim(@Param("row") FeedHealthDo row,
        @Param("token") String token,
        @Param("now") long now,
        @Param("manual") boolean manual);

    /**
     * 只提交仍由当前任务持有的租约。
     *
     * @param row 本轮报告和完成时间
     * @param token 本轮租约
     * @return 成功写入的记录数
     */
    int finish(@Param("row") FeedHealthDo row, @Param("token") String token);

    /**
     * 选择已启用并到期的来源。
     *
     * @param now 当前毫秒时间戳
     * @return 待检测来源标识列表
     */
    List<String> due(@Param("now") long now);

    /**
     * 查询同设备同固件已巡检来源的候选 ID，不额外请求其他来源。
     *
     * @param id 需要排除的当前来源
     * @param model 完整机型标识
     * @param firmware 来源固件要求
     * @param since 最早可接受的目录获取时间
     * @param candidates 当前目录的候选 ID 列表 JSON
     * @return 匹配其他来源的候选套件 ID
     */
    List<String> others(@Param("id") String id,
        @Param("model") String model,
        @Param("firmware") String firmware,
        @Param("since") long since,
        @Param("candidates") String candidates);
}

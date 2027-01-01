package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.dto.DeliveryHealth;
import com.morningtider.spk.platform.entity.DeliveryVersionDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 从调度关联和生产数据生成只读统计，异常复核使用乐观并发控制。 */
@Mapper
public interface DeliveryHealthMapper {
    /** 汇总窗口内的项目交付数据。 */
    List<DeliveryHealth.Project> projects(@Param("since") long since,
        @Param("cutoff") long cutoff);

    /** 按时间查看最近发生失败、补查或入队的检查轮次。 */
    List<DeliveryHealth.Incident> incidents(@Param("since") long since,
        @Param("cutoff") long cutoff);

    /** 仅列出最后一次成功检查之后未恢复且无待办补查的错误。 */
    List<DeliveryHealth.Alert> alerts(@Param("since") long since,
        @Param("cutoff") long cutoff);

    /** 受管主机最后一次联系时间。 */
    List<DeliveryHealth.Pool> pools();

    /**
     * 读取发行版与标签项目，不受交付统计窗口限制。
     *
     * @return 每个项目的最新观察及重发进度
     */
    List<DeliveryVersionDo> versions();

    /**
     * 读取流水线发布回执和旧版运行关联的有效制品。
     *
     * @return 当前仓库已公开的各套件版本
     */
    List<DeliveryVersionDo.Publication> publications();

    /** 当前所有等待复核的变更。 */
    List<DeliveryHealth.Hold> holds();

    /** 查询项目是否已挂起。 */
    boolean held(@Param("project") String project);

    /** 在发布事务中复核关联项目的挂起状态。 */
    boolean blocked(@Param("run") String run);

    /** 写入或更新待复核变更。 */
    void hold(DeliveryHealth.Hold hold);

    /** 仅解除页面实际展示的候选。 */
    int resolve(@Param("project") String project, @Param("token") String token);
}

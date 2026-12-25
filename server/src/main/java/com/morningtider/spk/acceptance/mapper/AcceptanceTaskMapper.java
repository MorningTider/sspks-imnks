package com.morningtider.spk.acceptance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 实机验收的互斥领取、取消与证据更新。
 */
@Mapper
public interface AcceptanceTaskMapper extends BaseMapper<AcceptanceTaskDo> {
    /**
     * 读取尚未入队的失败和待复核记录，不查询设备敏感字段。
     *
     * @return 任务号和终态
     */
    List<AcceptanceTaskDo> unreported();

    /**
     * 在事件写入事务中登记一次告警。
     *
     * @param id 验收任务号
     * @return 是否首次登记
     */
    int markReported(@Param("id") String id);

    /**
     * 查找冻结的整批任务。
     *
     * @param runId 运行
     * @param nodeId 节点
     * @return 全部目标
     */
    List<AcceptanceTaskDo> batch(@Param("runId") String runId,
        @Param("nodeId") String nodeId);

    /**
     * 读取工作台列表。
     *
     * @param runId 可选的运行标识
     * @return 最近任务
     */
    List<AcceptanceTaskDo> recent(@Param("runId") String runId);

    /**
     * 查找未被其他任务占用且全组均已授权的候选。
     *
     * @param now 当前时间
     * @return 下一项
     */
    AcceptanceTaskDo next(@Param("now") long now);

    /**
     * 按修订领取、授权或推进状态，取消后不能写入成功结果。
     *
     * @param row 新状态
     * @return 写入行数
     */
    int advance(AcceptanceTaskDo row);

    /**
     * 取消整轮、单节点，或撤销连接配置已更改的授权。
     *
     * @param runId 流程标识，与设备标识至少指定一个
     * @param nodeId 可选节点
     * @param deviceId 可选设备
     * @param now 当前时间
     */
    void cancel(@Param("runId") String runId,
        @Param("nodeId") String nodeId,
        @Param("deviceId") String deviceId,
        @Param("now") long now);

    /**
     * 对尚未接触设备的失效任务收尾。
     *
     * @param now 当前时间
     */
    void expire(@Param("now") long now);

    /**
     * 单实例重启时关闭未开始写入的预检，已开始的写入转为只读复核。
     *
     * @param now 当前时间
     */
    void recover(@Param("now") long now);
}

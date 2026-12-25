package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.artifact.entity.SpkOriginDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 在制品入库和发布事务内读写来源凭据及生效策略。
 */
@Mapper
public interface SpkSourceMapper {
    /**
     * 从回传任务回查真实运行关系。
     *
     * @param id 已领取并回传的任务
     * @return 任务及所属运行快照
     */
    SpkOriginDo build(String id);

    /**
     * 查询流程修订和触发方式。
     *
     * @param id 运行标识
     * @return 运行快照
     */
    SpkOriginDo workflow(String id);

    /**
     * 写入一条入库记录。
     *
     * @param origin 来源快照
     */
    void record(SpkOriginDo origin);

    /**
     * 原子记住首次需要实机验收的制品，后续运行和删除运行历史不能解除限制。
     *
     * @param id 制品标识
     * @param runId 流程标识
     */
    void rememberAcceptance(@Param("id") String id,
        @Param("runId") String runId);

    /**
     * 判断尚未公开的制品是否已经受实机门禁约束。
     *
     * @param id 制品标识
     * @return 首次发布必须经过实机验收
     */
    boolean requiresAcceptance(String id);

    /**
     * 按任务首次创建时间定位最近一轮实机验收，禁止跳过新失败而复用旧成功。
     *
     * @param id 制品标识
     * @return 最近运行标识
     */
    String latestAcceptance(String id);

    /**
     * 读取具有发布资格的原始证据。
     *
     * @param id 制品标识
     * @return 首次入库证据，旧数据可能为空
     */
    SpkOriginDo original(String id);

    /**
     * 读取首次入库和近期重复记录。
     *
     * @param id 制品标识
     * @return 最多 25 条记录
     */
    List<SpkOriginDo> history(String id);

    /**
     * 读取最后一版平台策略。
     *
     * @return 完整策略内容
     */
    String current();

    /**
     * 仅在版本未变化时追加策略。
     *
     * @param version 已读版本
     * @param json 新策略
     * @param actor 修改人
     * @param time 修改时间
     * @return 写入条数
     */
    int append(@Param("version") long version,
        @Param("json") String json,
        @Param("actor") String actor,
        @Param("time") long time);
}

package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.entity.UpstreamAnalysisReportDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读取和更新仓库分析报告。
 */
@Mapper
public interface UpstreamAnalysisReportMapper {
    /**
     * 读取项目最新保存的分析和尝试状态。
     *
     * @param projectId 项目标识
     * @return 报告记录，首次分析前为空
     */
    UpstreamAnalysisReportDo find(@Param("projectId") String projectId);

    /**
     * 保存分析结果，保留同一提交此前成功的报告。
     *
     * @param report 本次报告或失败摘要
     */
    void save(UpstreamAnalysisReportDo report);
}

package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisReportDto;
import java.util.List;

/**
 * 分析固定上游提交中已知的构建入口。
 */
public interface UpstreamAnalysisService {
    /**
     * 分析项目最近一次检测得到的提交。
     *
     * @param projectId 项目标识
     * @param commitSha 管理员当前查看的固定提交
     * @return 构建入口、候选模板和未知项
     */
    UpstreamAnalysisDto analyze(String projectId, String commitSha);

    /**
     * 按指定公开参数分析 Compose，结果仅用于本次预览。
     *
     * @param projectId 项目标识
     * @param commitSha 固定提交
     * @param parameters 参数列表
     * @return 解析后的构建入口
     */
    UpstreamAnalysisDto preview(String projectId,
        String commitSha,
        List<String> parameters);

    /**
     * 读取与当前候选及访问配置对应的已保存报告。
     *
     * @param projectId 项目标识
     * @param commitSha 当前候选的固定提交
     * @return 已保存的报告及失败摘要，未分析时为空
     */
    UpstreamAnalysisReportDto latest(String projectId, String commitSha);
}

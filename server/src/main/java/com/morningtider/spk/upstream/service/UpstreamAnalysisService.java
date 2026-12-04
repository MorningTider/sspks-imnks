package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;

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
}

package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;

/**
 * 解析上游仓库版本候选，不触发构建。
 */
public interface UpstreamVersionService {
    /**
     * 预览指定来源当前对应的固定提交。
     *
     * @param repository GitHub 仓库地址
     * @param source RELEASE、TAG 或 BRANCH
     * @param ref 显式指定的 Tag 或分支名
     * @return 候选引用和提交 SHA
     */
    UpstreamCandidateDto preview(String repository, String source, String ref);
}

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
     * @param source RELEASE、TAG、LATEST_TAG、BRANCH 或 FALLBACK
     * @param ref 显式指定的 Tag、自动 Tag 前缀或分支名
     * @param fallbackBranch FALLBACK 模式最后尝试的分支
     * @return 候选引用和提交 SHA
     */
    // prettier-ignore
    UpstreamCandidateDto preview(String repository
            , String source
            , String ref
            , String fallbackBranch);

    /**
     * 本地校验项目配置，不访问 GitHub。
     *
     * @param repository GitHub 仓库地址
     * @param source 版本来源
     * @param ref 指定 Tag、自动 Tag 前缀或分支
     * @param fallbackBranch 回退分支
     */
    // prettier-ignore
    void validate(String repository
            , String source
            , String ref
            , String fallbackBranch);
}

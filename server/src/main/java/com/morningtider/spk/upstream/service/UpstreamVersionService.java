package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.GithubApiProbeDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;

/**
 * 解析上游仓库版本候选，不触发构建。
 */
public interface UpstreamVersionService {
    /**
     * 通过 GitHub 官方接口验证已保存的 API 凭证，不改变当前绑定。
     *
     * @param id 凭证标识
     * @return 账户匹配和请求额度
     */
    GithubApiProbeDto probeGithubApi(String id);

    /**
     * 检查当前提交是否继承上一次观察到的提交。
     *
     * @param repository GitHub 仓库地址
     * @param previous 上一次的提交 SHA
     * @param current 当前的提交 SHA
     * @return 当前提交包含上一次提交时返回 true
     */
    boolean isFastForward(String repository, String previous, String current);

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

    UpstreamCandidateDto previewWithPrereleases(String repository,
        String source,
        String ref,
        String fallbackBranch);

    /**
     * 读取指定 GitHub 发行标签并固定其提交和资产清单。
     *
     * @param repository GitHub 仓库地址
     * @param tag 发行标签
     * @return 发行版信息
     */
    UpstreamCandidateDto releaseByTag(String repository, String tag);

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

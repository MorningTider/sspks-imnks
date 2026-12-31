package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.GithubApiProbeDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamException;

/**
 * 解析上游仓库版本候选，不触发构建。
 */
public interface UpstreamVersionService {
    /** 获取与固定提交对应的正式 Release，拒绝预发布和标签漂移。 */
    UpstreamCandidateDto stableRelease(String repository,
        String tag,
        String commit,
        String githubCredentialId);

    /** 为项目查询选择 API 凭证，未指定时沿用平台策略。 */
    UpstreamCandidateDto preview(String repository,
        String source,
        String ref,
        String fallbackBranch,
        boolean includePrereleases,
        String githubCredentialId);

    /** 通过项目的 API 凭证检查分支继承关系。 */
    boolean isFastForward(String repository,
        String previous,
        String current,
        String githubCredentialId);

    /** 使用项目指定的 API 身份读取固定发行版。 */
    UpstreamCandidateDto releaseByTag(String repository,
        String tag,
        String githubCredentialId);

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
     * 匿名读取固定标签的公开 GitHub 发行说明，不解析新提交。
     *
     * @param repository GitHub 仓库地址
     * @param tag 运行快照中的完整发行标签
     * @return 原始 Markdown 正文，未找到对应的公开发行版或正文时返回空字符串
     * @throws UpstreamException 地址或标签无效、请求失败或响应超过 8 MiB 时抛出
     */
    String releaseNotesByTag(String repository, String tag);

    /** 匿名读取指定完整 SHA 的公开标题，不访问分支头或使用平台的 API 凭证。 */
    String publicCommitTitle(String repository, String commit);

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

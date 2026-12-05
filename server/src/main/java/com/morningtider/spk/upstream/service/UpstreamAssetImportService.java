package com.morningtider.spk.upstream.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;

/**
 * 导入已确认的发行版 SPK 或准备构建用附件。
 */
public interface UpstreamAssetImportService {
    /**
     * 重新核对上游候选并暂存指定 SPK。
     *
     * @param projectId 项目标识
     * @param commitSha 用户预览时的提交
     * @param name 附件文件名
     * @param digest 预览时的 SHA-256
     * @return 安装包记录
     * @throws Exception 读取和存储失败时抛出
     */
    // prettier-ignore
    SpkArtifactDto importAsset(String projectId
            , String commitSha
            , String name
            , String digest) throws Exception;

    /**
     * 校验发行附件的原始摘要，将其封装为流水线可固定的依赖归档。
     *
     * @param projectId 项目标识
     * @param commitSha 已确认的发行版提交
     * @param releaseTag 已确认的发行标签
     * @param name 发行附件的文件名
     * @param digest 已确认的原始 SHA-256
     * @return 构建依赖归档的摘要和大小
     */
    BuildDependencyArchiveDto prepareBuildAsset(String projectId,
        String commitSha,
        String releaseTag,
        String name,
        String digest);
}

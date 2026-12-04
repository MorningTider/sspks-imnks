package com.morningtider.spk.upstream.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;

/**
 * 将已确认的正式 Release 成品导入安装包草稿仓库。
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
}

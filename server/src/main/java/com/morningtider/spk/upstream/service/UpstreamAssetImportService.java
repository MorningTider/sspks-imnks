package com.morningtider.spk.upstream.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import java.io.IOException;
import java.nio.file.Path;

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
     * 下载发行附件到调用方管理的暂存文件。
     *
     * @param asset 已固定的发行附件
     * @param target 暂存文件
     */
    void download(UpstreamAssetDto asset, Path target);

    /**
     * 对照发行附件检查暂存文件的大小及摘要。
     *
     * @param asset 已固定的发行附件
     * @param file 暂存文件
     * @return 文件与附件的大小及摘要一致时返回真
     * @throws IOException 文件无法读取时抛出
     */
    boolean matchesAsset(UpstreamAssetDto asset, Path file) throws IOException;

    /**
     * 入库发行附件，复用已入库的同一来源。
     *
     * @param projectId 项目标识
     * @param runId 实际执行的流水线运行，独立导入传空值
     * @param candidate 检测时固定的发行版
     * @param asset 已选定的发行附件
     * @param file 已下载的附件
     * @return 入库安装包
     * @throws Exception 校验或入库失败时抛出
     */
    SpkArtifactDto storeDetectedAsset(String projectId,
        String runId,
        UpstreamCandidateDto candidate,
        UpstreamAssetDto asset,
        Path file) throws Exception;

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

    /**
     * 根据已固定的发行版准备唯一匹配的已校验附件。
     *
     * @param candidate 上游节点保存的发行版快照
     * @param name 附件文件名
     * @return 可传给构建节点的归档
     */
    BuildDependencyArchiveDto prepareSnapshotAsset(UpstreamCandidateDto candidate,
        String name);

    /**
     * 为公开 GitHub 仓库下载固定提交的归档，并保存供 Worker 核对的 Git 树身份。
     *
     * @param repository 公开 GitHub 仓库
     * @param commit 固定提交 SHA
     * @return 已保存的源码归档
     */
    BuildDependencyArchiveDto prepareSourceArchive(String repository,
        String commit);
}

package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.upstream.component.GithubAssetDownloader;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.entity.UpstreamImportDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamImportMapper;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 从持久化配置重新解析附件，下载到草稿仓库。
 */
@Service
public class UpstreamAssetImportServiceImpl
    implements UpstreamAssetImportService
{

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private GithubAssetDownloader downloader;

    @Resource
    private PackageStore packages;

    @Resource
    private UpstreamImportMapper upstreamImportMapper;

    // prettier-ignore
    @Override
    public SpkArtifactDto importAsset(String projectId
            , String commitSha
            , String name
            , String digest) throws Exception {
        if (commitSha == null || name == null || digest == null
                || !name.toLowerCase(Locale.ROOT).endsWith(".spk")
                || !digest.matches("sha256:[a-fA-F0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate = projects.check(projectId).candidate();
        if (!"RELEASE".equals(candidate.source()) || !commitSha.equals(candidate.commitSha())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        UpstreamAssetDto asset = candidate.assets().stream()
            .filter(item -> name.equals(item.name()) && digest.equals(item.digest()))
            .findFirst()
            .orElseThrow(() -> new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED));
        Path temporary = Files.createTempFile("upstream-spk-", ".tmp");
        try {
            try {
                downloader.download(asset, temporary);
            } catch (IOException | IllegalArgumentException exception) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE, exception);
            }
            SpkArtifactDto artifact = packages.importFile(temporary, digest.substring("sha256:".length()));
            recordImport(projectId, candidate, asset, artifact);
            return artifact;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    // prettier-ignore
    private void recordImport(String projectId
            , UpstreamCandidateDto candidate
            , UpstreamAssetDto asset
            , SpkArtifactDto artifact) {
        String identity = String.join("\n", projectId, artifact.getId(), candidate.ref(),
            candidate.commitSha(), asset.downloadUrl());
        UpstreamImportDo imported = new UpstreamImportDo();
        imported.setId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
        imported.setProjectId(projectId);
        imported.setArtifactId(artifact.getId());
        imported.setReleaseTag(candidate.ref());
        imported.setCommitSha(candidate.commitSha());
        imported.setAssetName(asset.name());
        imported.setDownloadUrl(asset.downloadUrl());
        imported.setSha256(artifact.getSha256());
        imported.setImportedAt(Instant.now().toString());
        try {
            upstreamImportMapper.insert(imported);
        } catch (DataAccessException exception) {
            // SQLite 的唯一键冲突也可能被归类为未分类 SQL 异常。
            if (upstreamImportMapper.selectById(imported.getId()) == null) {
                throw exception;
            }
        }
    }
}

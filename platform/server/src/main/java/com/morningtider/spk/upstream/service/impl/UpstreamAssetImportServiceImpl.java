package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.component.GithubAssetDownloader;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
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

    // prettier-ignore
    @Override
    public SpkArtifactDto importAsset(String projectId
            , String commitSha
            , String name
            , String digest) throws Exception {
        if (commitSha == null || name == null || digest == null
                || !name.toLowerCase(Locale.ROOT).endsWith(".spk")
                || !digest.matches("sha256:[a-fA-F0-9]{64}")) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate = projects.check(projectId).candidate();
        if (!"RELEASE".equals(candidate.source()) || !commitSha.equals(candidate.commitSha())) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        UpstreamAssetDto asset = candidate.assets().stream()
            .filter(item -> name.equals(item.name()) && digest.equals(item.digest()))
            .findFirst()
            .orElseThrow(() -> new ServiceException(PlatformErrorCode.UPSTREAM_ASSET_CHANGED));
        Path temporary = Files.createTempFile("upstream-spk-", ".tmp");
        try {
            try {
                downloader.download(asset, temporary);
            } catch (IOException | IllegalArgumentException exception) {
                throw new ServiceException(PlatformErrorCode.UPSTREAM_ASSET_UNAVAILABLE, exception);
            }
            return packages.importFile(temporary, digest.substring("sha256:".length()));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

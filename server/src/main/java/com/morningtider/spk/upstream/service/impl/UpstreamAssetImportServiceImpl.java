package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 从持久化配置重新解析附件并校验下载。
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

    @Resource
    private BuildDependencyArchiveService dependencyArchives;

    @Resource
    private ObjectMapper objectMapper;

    // prettier-ignore
    @Override
    public SpkArtifactDto importAsset(String projectId
            , String commitSha
            , String name
            , String digest) throws Exception {
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".spk")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate = checkedRelease(projectId, commitSha, digest);
        UpstreamAssetDto asset = releaseAsset(candidate, name, digest);
        Path temporary = Files.createTempFile("upstream-spk-", ".tmp");
        try {
            download(asset, temporary);
            SpkArtifactDto artifact = packages.importFile(temporary, digest.substring("sha256:".length()));
            recordImport(projectId, candidate, asset, artifact);
            return artifact;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public synchronized BuildDependencyArchiveDto prepareBuildAsset(String projectId,
        String commitSha,
        String releaseTag,
        String name,
        String digest) {
        if (releaseTag == null ||
            releaseTag.isBlank() ||
            name == null ||
            !name.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,199}") ||
            name.toLowerCase(Locale.ROOT).endsWith(".spk")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        BuildDependencyArchiveDto.Settings settings = dependencyArchives.list();
        if (!settings.enabled()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        }
        UpstreamCandidateDto candidate = checkedRelease(projectId,
            commitSha,
            digest);
        if (!releaseTag.equals(candidate.ref())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        UpstreamAssetDto asset = releaseAsset(candidate, name, digest);
        if (asset.size() <= 0 || asset.size() > settings.maxUploadBytes()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE);
        }
        try {
            Path raw = Files.createTempFile("upstream-build-asset-", ".tmp");
            try {
                if (Files.getFileStore(raw).getUsableSpace() / 3 < asset.size()) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_SPACE);
                }
                download(asset, raw);
                Path archive = Files.createTempFile("upstream-build-archive-",
                    ".tar.gz");
                try {
                    archiveAsset(candidate, asset, raw, archive);
                    try (InputStream content = Files.newInputStream(archive)) {
                        return dependencyArchives.upload(content,
                            Files.size(archive),
                            null);
                    }
                } finally {
                    Files.deleteIfExists(archive);
                }
            } finally {
                Files.deleteIfExists(raw);
            }
        } catch (IOException exception) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE,
                exception);
        }
    }

    private UpstreamCandidateDto checkedRelease(String projectId,
        String commitSha,
        String digest) {
        if (commitSha == null ||
            digest == null ||
            !digest.matches("sha256:[a-fA-F0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate = projects.check(projectId).candidate();
        if (!"RELEASE".equals(candidate.source()) ||
            !commitSha.equals(candidate.commitSha())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        return candidate;
    }

    private UpstreamAssetDto releaseAsset(UpstreamCandidateDto candidate,
        String name,
        String digest) {
        return candidate
            .assets()
            .stream()
            .filter(item -> name.equals(item.name()) && digest.equals(item.digest()))
            .findFirst()
            .orElseThrow(() ->
                new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED));
    }

    private void download(UpstreamAssetDto asset, Path target) {
        try {
            downloader.download(asset, target);
        } catch (IOException | IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE,
                exception);
        }
    }

    private void archiveAsset(UpstreamCandidateDto candidate,
        UpstreamAssetDto asset,
        Path raw,
        Path archive) throws IOException {
        if (Files.size(raw) != asset.size()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
        try (DigestInputStream source = new DigestInputStream(Files.newInputStream(raw),
                digest);
            TarArchiveOutputStream output = new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(archive)))) {
            output.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            output.putArchiveEntry(fileEntry(asset.name(), asset.size()));
            source.transferTo(output);
            output.closeArchiveEntry();
            String observed =
                "sha256:" + HexFormat.of().formatHex(digest.digest());
            if (!observed.equalsIgnoreCase(asset.digest())) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
            byte[] provenance = objectMapper.writeValueAsBytes(new ReleaseProvenance(candidate.ref(),
                    candidate.commitSha(),
                    asset.name(),
                    asset.downloadUrl(),
                    observed,
                    asset.size()));
            output.putArchiveEntry(fileEntry(".spk-release.json", provenance.length));
            output.write(provenance);
            output.closeArchiveEntry();
        }
    }

    private TarArchiveEntry fileEntry(String name, long size) {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(size);
        entry.setMode(0644);
        entry.setModTime(0);
        return entry;
    }

    private record ReleaseProvenance(String tag,
        String commitSha,
        String name,
        String downloadUrl,
        String digest,
        long size) {}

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

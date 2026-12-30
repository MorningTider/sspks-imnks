package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto.EntryDigest;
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
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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

    private static final String RELEASE_MANIFEST = ".spk-release.json";

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private GithubAssetDownloader downloader;

    @Resource
    private ForgeAssets forgeAssets;

    @Resource
    private GithubUpstreamVersionService github;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private SpkSourceService sourcePolicy;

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
        SpkArtifactDto existing = findImportedAsset(projectId, candidate, asset);
        if (existing != null) {
            sourcePolicy.requireOriginal(existing);
            sourcePolicy.requireAllowed(existing, null);
            return existing;
        }
        Path temporary = Files.createTempFile("upstream-spk-", ".tmp");
        try {
            download(asset, temporary);
            return storeDetectedAsset(projectId, null, candidate, asset, temporary);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public SpkArtifactDto storeDetectedAsset(String projectId,
        String runId,
        UpstreamCandidateDto candidate,
        UpstreamAssetDto asset,
        Path file) throws Exception {
        if (!"RELEASE".equals(candidate.source()) ||
            !candidate.assets().contains(asset) ||
            !asset.name().toLowerCase(Locale.ROOT).endsWith(".spk") ||
            asset.digest() == null ||
            !asset.digest().matches("sha256:[a-fA-F0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        SpkArtifactDto existing = findImportedAsset(projectId,
            candidate,
            asset);
        if (existing != null) {
            sourcePolicy.requireOriginal(existing);
            sourcePolicy.requireAllowed(existing, runId);
            return existing;
        }
        SpkArtifactDto artifact = packages.importFile(file,
            attachmentSha256(asset),
            SpkOriginInput.upstream(projectId,
                runId,
                candidate.ref() + " · " + asset.name()));
        recordImport(projectId, candidate, asset, artifact);
        return artifact;
    }

    private SpkArtifactDto findImportedAsset(String projectId,
        UpstreamCandidateDto candidate,
        UpstreamAssetDto asset) {
        List<UpstreamImportDo> matches = upstreamImportMapper.selectList(Wrappers.lambdaQuery(UpstreamImportDo.class)
                .eq(UpstreamImportDo::getProjectId, projectId)
                .eq(UpstreamImportDo::getCommitSha, candidate.commitSha())
                .eq(UpstreamImportDo::getReleaseTag, candidate.ref())
                .eq(UpstreamImportDo::getSha256, attachmentSha256(asset))
                .eq(UpstreamImportDo::getAssetName, asset.name())
                .eq(UpstreamImportDo::getDownloadUrl, asset.downloadUrl()));
        if (!matches.isEmpty()) {
            String id = matches.getFirst().getArtifactId();
            packages.verifyFile(id);
            return packages.find(id, false);
        }
        return null;
    }

    private String attachmentSha256(UpstreamAssetDto asset) {
        return asset
            .digest()
            .substring("sha256:".length())
            .toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean matchesAsset(UpstreamAssetDto asset,
        Path file) throws IOException {
        if (Files.size(file) != asset.size()) {
            return false;
        }
        MessageDigest digest = sha256();
        try (DigestInputStream source = new DigestInputStream(Files.newInputStream(file),
                digest)) {
            source.transferTo(OutputStream.nullOutputStream());
        }
        return attachmentSha256(asset).equals(HexFormat.of().formatHex(digest.digest()));
    }

    @Override
    public synchronized BuildDependencyArchiveDto prepareBuildAsset(String projectId,
        String commitSha,
        String releaseTag,
        String name,
        String digest) {
        if (releaseTag == null ||
            releaseTag.isBlank() ||
            !validDependencyName(name)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate = checkedRelease(projectId,
            commitSha,
            digest);
        if (!releaseTag.equals(candidate.ref())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        }
        return prepareArchive(candidate, releaseAsset(candidate, name, digest));
    }

    @Override
    public BuildDependencyArchiveDto prepareSnapshotAsset(UpstreamCandidateDto candidate,
        String name) {
        if (!validDependencyName(name)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        List<UpstreamAssetDto> matches = candidate
            .assets()
            .stream()
            .filter(asset -> asset.name().equals(name))
            .toList();
        if (matches.size() != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        }
        return prepareArchive(candidate, matches.getFirst());
    }

    @Override
    public BuildDependencyArchiveDto prepareSourceArchive(String repository,
        String commit) {
        git.validate(repository, "BRANCH", "source-archive");
        GithubUpstreamVersionService.SourceReference reference =
            github.sourceReference(repository, commit);
        BuildDependencyArchiveDto.Settings settings = dependencyArchives.list();
        if (!settings.enabled()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        }
        try {
            Path raw = Files.createTempFile("spk-source-", ".tar.gz");
            try {
                long limit = Math.min(settings.maxUploadBytes(),
                    Math.min(256L * 1024 * 1024,
                        Files.getFileStore(raw).getUsableSpace() / 3));
                downloader.downloadSource(reference.owner(),
                    reference.repository(),
                    commit,
                    raw,
                    limit);
                Path wrapper = Files.createTempFile("spk-source-wrapper-",
                    ".tar.gz");
                try {
                    byte[] provenance = objectMapper.writeValueAsBytes(reference);
                    try (TarArchiveOutputStream output =
                            new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(wrapper)))) {
                        output.putArchiveEntry(fileEntry("source.tar.gz", Files.size(raw)));
                        Files.copy(raw, output);
                        output.closeArchiveEntry();
                        output.putArchiveEntry(fileEntry("source.json", provenance.length));
                        output.write(provenance);
                        output.closeArchiveEntry();
                    }
                    try (InputStream content = Files.newInputStream(wrapper)) {
                        return dependencyArchives.upload(content,
                            Files.size(wrapper),
                            null);
                    }
                } finally {
                    Files.deleteIfExists(wrapper);
                }
            } finally {
                Files.deleteIfExists(raw);
            }
        } catch (IOException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE,
                exception);
        }
    }

    private synchronized BuildDependencyArchiveDto prepareArchive(UpstreamCandidateDto candidate,
        UpstreamAssetDto asset) {
        if (!"RELEASE".equals(candidate.source()) ||
            candidate.commitSha() == null ||
            asset.digest() == null ||
            !asset.digest().matches("sha256:[a-fA-F0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        BuildDependencyArchiveDto.Settings settings = dependencyArchives.list();
        if (!settings.enabled()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_STORAGE);
        }
        if (asset.size() <= 0 || asset.size() > settings.maxUploadBytes()) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE);
        }
        try {
            String expectedDigest = asset.digest().toLowerCase(Locale.ROOT);
            byte[] provenance = objectMapper.writeValueAsBytes(new ReleaseProvenance(candidate.ref(),
                    candidate.commitSha(),
                    asset.name(),
                    asset.downloadUrl(),
                    expectedDigest,
                    asset.size()));
            Optional<BuildDependencyArchiveDto> cached =
                dependencyArchives.findMatching(settings,
                    List.of(new EntryDigest(asset.name(),
                            asset.size(),
                            expectedDigest.substring(7)),
                        new EntryDigest(RELEASE_MANIFEST,
                            provenance.length,
                            HexFormat.of().formatHex(sha256().digest(provenance)))));
            if (cached.isPresent()) {
                return cached.get();
            }
            Path raw = Files.createTempFile("upstream-build-asset-", ".tmp");
            try {
                if (Files.getFileStore(raw).getUsableSpace() / 3 < asset.size()) {
                    throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_SPACE);
                }
                download(asset, raw);
                Path archive = Files.createTempFile("upstream-build-archive-",
                    ".tar.gz");
                try {
                    archiveAsset(asset, raw, archive, provenance);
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

    private static boolean validDependencyName(String name) {
        return (name != null &&
            name.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,199}") &&
            !name.toLowerCase(Locale.ROOT).endsWith(".spk"));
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

    @Override
    public void download(UpstreamAssetDto asset, Path target) {
        try {
            if (ForgeAssets.managed(asset)) forgeAssets.download(asset, target);
            else downloader.download(asset, target);
        } catch (SocketTimeoutException
            | SocketException
            | EOFException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_TRANSFER_INTERRUPTED,
                exception);
        } catch (IOException | IllegalArgumentException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE,
                exception);
        }
    }

    private void archiveAsset(UpstreamAssetDto asset,
        Path raw,
        Path archive,
        byte[] provenance) throws IOException {
        if (Files.size(raw) != asset.size()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        MessageDigest digest = sha256();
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
            output.putArchiveEntry(fileEntry(RELEASE_MANIFEST, provenance.length));
            output.write(provenance);
            output.closeArchiveEntry();
        }
    }

    private MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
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

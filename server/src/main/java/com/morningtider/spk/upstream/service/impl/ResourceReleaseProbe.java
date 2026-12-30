package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamResourceDto.Location;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.ResourceReleaseCache.Key;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 核验并缓存资源库跟踪的正式发行附件，不导入安装包或触发发布。 */
@Component
class ResourceReleaseProbe {

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private ForgeReleases forges;

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private ResourceReleaseCache cache;

    /**
     * 按当前规则固定唯一的正式版 SPK，发行标签和安装包版本均须前进。
     *
     * @param repository HTTPS 仓库地址
     * @param suffix 附件名后缀或带版本变量的文件名
     * @param tagPrefix 可选的发行标签前缀
     * @param previous 同一规则已核验的修订，首次查询传空值
     * @return 核验后的取件参数，标签和摘要未变时复用原修订
     * @throws UpstreamException 查询失败、版本未前进或附件不符合要求
     */
    Location resolve(String repository,
        String suffix,
        String tagPrefix,
        Location previous) {
        String prefix = tagPrefix == null ? "" : tagPrefix.strip();
        if (repository == null ||
            suffix == null ||
            !ReleaseSpkSelector.valid(suffix.toLowerCase(Locale.ROOT))) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_INVALID);
        }
        UpstreamCandidateDto release = latest(repository, prefix);
        String tag = release.ref();
        if (tag == null || release.commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_NOT_FOUND);
        }
        GitVersions.VersionTag next = stable(tag, prefix);
        UpstreamAssetDto asset = ReleaseSpkSelector.select(release, suffix);
        String sha256 = asset
            .digest()
            .substring("sha256:".length())
            .toLowerCase(Locale.ROOT);
        Key key = new Key(repository, tag, suffix, sha256);
        boolean unchanged = previous != null && tag.equals(previous.tag());
        if (unchanged) {
            if (!sha256.equalsIgnoreCase(previous.sha256())) {
                throw new UpstreamException(UpstreamErrorCode.RESOURCE_TAG_REPLACED);
            }
            if (cache.verified(key)) return previous;
        } else if (previous != null) {
            GitVersions.VersionTag before = stable(previous.tag(), prefix);
            if (SpkVersion.compareParts(next.version(), before.version()) <= 0) {
                throw new UpstreamException(UpstreamErrorCode.RESOURCE_VERSION_NOT_NEWER);
            }
        }
        try {
            Path file = Files.createTempFile("resource-release-", ".spk");
            try {
                imports.download(asset, file);
                if (!imports.matchesAsset(asset, file)) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                }
                Location verified = verifyPackage(key,
                    prefix,
                    previous,
                    unchanged,
                    SpkInspector.inspectForStorage(file).fields());
                cache.save(key, release, asset, file);
                return verified;
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException | IllegalArgumentException failure) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE,
                failure);
        }
    }

    private Location verifyPackage(Key key,
        String prefix,
        Location previous,
        boolean unchanged,
        Map<String, String> info) {
        String id = info.get("package");
        String version = info.get("version");
        if (!SpkVersion.isNumeric(version) ||
            List.of("yes", "true", "1").contains(info.getOrDefault("beta", "").strip().toLowerCase(Locale.ROOT))) {
            throw new UpstreamException(UpstreamErrorCode.RESOURCE_UNSTABLE_SPK);
        }
        if (previous != null) {
            if (!id.equals(previous.packageId())) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
            }
            if (unchanged) {
                if (!version.equals(previous.packageVersion())) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                }
                return previous;
            }
            if (!SpkVersion.isNumeric(previous.packageVersion()) ||
                SpkVersion.compare(version, previous.packageVersion()) <= 0) {
                throw new UpstreamException(UpstreamErrorCode.RESOURCE_VERSION_NOT_NEWER);
            }
        }
        return new Location(key.repository(),
            null,
            key.tag(),
            key.suffix(),
            null,
            key.sha256(),
            null,
            true,
            prefix,
            id,
            version);
    }

    private UpstreamCandidateDto latest(String repository, String prefix) {
        if (repository.startsWith("https://github.com/")) {
            return versions.preview(repository, "RELEASE", prefix, "");
        }
        GitForge protocol = forges.validate(repository,
            "RELEASE",
            prefix,
            "",
            true,
            false);
        return forges.preview(protocol,
            repository,
            "RELEASE",
            prefix,
            "",
            false,
            null);
    }

    private GitVersions.VersionTag stable(String tag, String prefix) {
        GitVersions.VersionTag version = GitVersions.versionTag(tag, prefix);
        if (version == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
        }
        return version;
    }
}

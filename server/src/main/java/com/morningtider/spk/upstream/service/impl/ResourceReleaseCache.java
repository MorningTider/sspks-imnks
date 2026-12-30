package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 按内容摘要保存已核验的发行附件。取件记录单独绑定仓库、标签与规则，
 * 不缓存访问凭证、签名查询串、未选中的附件或可执行的下载请求。
 */
@Component
class ResourceReleaseCache {

    @Value("${platform.storage}")
    private String storage;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private UpstreamAssetImportService imports;

    record Key(String repository, String tag, String suffix, String sha256) {
        Key {
            if (sha256 == null || !sha256.matches("[a-f0-9]{64}")) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
        }
    }

    record Cached(UpstreamCandidateDto release,
        UpstreamAssetDto asset,
        Path file) {}

    private record Receipt(Key key,
        String commit,
        String name,
        long size,
        String source) {}

    private Path directory() {
        return Path.of(storage).resolve("resource-releases");
    }

    private Path receipt(Key key) throws IOException {
        return directory().resolve(UUID.nameUUIDFromBytes(mapper.writeValueAsBytes(key)) + ".json");
    }

    /** 定时检查已重新确认远端标签与摘要，缺少或损坏的本地副本可以原样补齐。 */
    boolean verified(Key key) {
        try {
            return read(key) != null;
        } catch (IOException
            | IllegalArgumentException
            | UpstreamException failure) {
            return false;
        }
    }

    /** 命中时也核验文件大小、来源、唯一附件名和运行快照固定的摘要。 */
    Cached read(Key key) throws IOException {
        Path receipt = receipt(key);
        Path file = directory().resolve(key.sha256() + ".spk");
        if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        Receipt saved = mapper.readValue(receipt.toFile(), Receipt.class);
        if (!key.equals(saved.key()) ||
            saved.commit() == null ||
            saved.name() == null ||
            saved.source() == null ||
            !saved.source().equals(source(saved.source()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        UpstreamAssetDto asset = new UpstreamAssetDto(saved.name(),
            saved.size(),
            "sha256:" + key.sha256(),
            saved.source());
        UpstreamCandidateDto release = new UpstreamCandidateDto("RELEASE",
            key.tag(),
            saved.commit(),
            List.of(asset));
        ReleaseSpkSelector.select(release, key.suffix());
        if (!imports.matchesAsset(asset, file)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return new Cached(release, asset, file);
    }

    /** 先原子落盘完整的文件，再发布来源记录。中断时没有记录的附件不会被使用。 */
    void save(Key key,
        UpstreamCandidateDto release,
        UpstreamAssetDto asset,
        Path verified) throws IOException {
        if (!key.tag().equals(release.ref()) ||
            !("sha256:" + key.sha256()).equalsIgnoreCase(asset.digest()) ||
            !asset.equals(ReleaseSpkSelector.select(release, key.suffix()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        Receipt saved = new Receipt(key,
            release.commitSha(),
            asset.name(),
            asset.size(),
            source(asset.downloadUrl()));
        Path root = Files.createDirectories(directory());
        Path target = root.resolve(key.sha256() + ".spk");
        Path part = Files.createTempFile(root, "release-", ".part");
        try {
            if (Files.getFileStore(root).getUsableSpace() / 2 < asset.size()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            Files.copy(verified, part, StandardCopyOption.REPLACE_EXISTING);
            if (!imports.matchesAsset(asset, part)) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
            Files.move(part,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            part = Files.createTempFile(root, "source-", ".part");
            mapper.writeValue(part.toFile(), saved);
            Files.move(part,
                receipt(key),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private String source(String url) {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) ||
            uri.getHost() == null ||
            uri.getUserInfo() != null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return "https://" + uri.getRawAuthority() + uri.getRawPath();
    }
}

package com.morningtider.spk.repository.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.entity.DsmAcceptanceSourceDo;
import com.morningtider.spk.repository.mapper.DsmAcceptanceSourceMapper;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 使用一次显示的随机凭据限制验收目录，公开发布状态独立管理。
 */
@Service
public class DsmAcceptanceSourceServiceImpl
    implements DsmAcceptanceSourceService
{

    private static final Duration VALIDITY = Duration.ofHours(24);
    private static final List<String> ELIGIBLE_STATES = List.of("DRAFT",
        "APPROVED",
        "PUBLISHED");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Value("${platform.repository-base-url}")
    private String baseUrl;

    @Resource
    private PlatformSettingsService targetPolicy;

    @Resource
    private DsmAcceptanceSourceMapper sources;

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private PackageStore packages;

    @Override
    public Selection status(String packageId) {
        DsmAcceptanceSourceDo source = sources.selectById(packageId);
        if (source == null ||
            source.getExpiresAt() <= Instant.now().toEpochMilli()) {
            return null;
        }
        SpkArtifactDto artifact = packages.find(source.getArtifactId(), false);
        return eligible(artifact) ? status(source, artifact, null) : null;
    }

    @Override
    public Selection select(String packageId,
        String artifactId,
        boolean create) {
        if (baseUrl.isBlank()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }
        SpkArtifactDto artifact = packages.find(artifactId, false);
        if (!packageId.equals(artifact.getPackageId()) ||
            !eligible(artifact) ||
            repository
                .acceptanceCatalog(artifact,
                    packages.verificationFile(artifactId),
                    targetPolicy.acceptanceFirmware(),
                    baseUrl,
                    "")
                .packages()
                .isEmpty()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }

        Instant now = Instant.now();
        if (!create) {
            DsmAcceptanceSourceDo source = sources.selectArtifact(packageId,
                artifactId,
                now.toEpochMilli());
            if (source == null) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_EXPIRED);
            }
            return status(source, artifact, null);
        }

        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        DsmAcceptanceSourceDo source = new DsmAcceptanceSourceDo();
        source.setPackageId(packageId);
        source.setArtifactId(artifactId);
        source.setTokenHash(hash(token));
        source.setExpiresAt(now.plus(VALIDITY).toEpochMilli());
        if (sources.replaceSource(source) == 0) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }
        return status(source, artifact, url(token));
    }

    @Override
    public void revoke(String packageId) {
        sources.deleteById(packageId);
    }

    @Override
    public DsmRepositoryVo catalog(String token,
        String firmware,
        String language) {
        DsmAcceptanceSourceDo source = requireSource(token);
        if (firmware == null) {
            return new DsmRepositoryVo(List.of());
        }
        Download download = requireArtifact(source, source.getArtifactId());
        return repository.acceptanceCatalog(download.artifact(),
            download.file(),
            firmware,
            url(token),
            language);
    }

    @Override
    public Download download(String token, String artifactId) {
        return requireArtifact(requireSource(token), artifactId);
    }

    private DsmAcceptanceSourceDo requireSource(String token) {
        if (baseUrl.isBlank() || !token.matches("[0-9a-f]{64}")) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        DsmAcceptanceSourceDo source = sources.selectOne(Wrappers.<DsmAcceptanceSourceDo>lambdaQuery()
                .eq(DsmAcceptanceSourceDo::getTokenHash, hash(token))
                .gt(DsmAcceptanceSourceDo::getExpiresAt,
                    Instant.now().toEpochMilli()));
        if (source == null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        return source;
    }

    private Download requireArtifact(DsmAcceptanceSourceDo source,
        String artifactId) {
        if (!source.getArtifactId().equals(artifactId)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        SpkArtifactDto artifact = packages.find(artifactId, false);
        if (!eligible(artifact) ||
            !source.getPackageId().equals(artifact.getPackageId())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        return new Download(artifact, packages.verificationFile(artifactId));
    }

    private boolean eligible(SpkArtifactDto artifact) {
        return (!artifact.isPublicReleaseBlocked() &&
            ELIGIBLE_STATES.contains(artifact.getState()));
    }

    private Selection status(DsmAcceptanceSourceDo source,
        SpkArtifactDto artifact,
        String url) {
        return new Selection(artifact.getId(),
            artifact.getVersion(),
            Instant.ofEpochMilli(source.getExpiresAt()),
            url);
    }

    private String url(String token) {
        return (baseUrl.replaceFirst("/+$", "") +
            "/api/public/acceptance/" +
            token +
            "/");
    }

    private String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable",
                exception);
        }
    }
}

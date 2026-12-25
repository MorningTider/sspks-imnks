package com.morningtider.spk.repository.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.entity.DsmAcceptanceSourceDo;
import com.morningtider.spk.repository.mapper.DsmAcceptanceSourceMapper;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import com.morningtider.spk.signing.exception.SigningException;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
    private DeviceService devices;

    @Resource
    private SpkSourceService sourcePolicy;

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
    public List<Selection> deviceSources(String packageId, String deviceId) {
        List<Selection> result = new ArrayList<>();
        for (DsmAcceptanceSourceDo source : sources.activeForPackage(packageId,
            deviceId,
            Instant.now().toEpochMilli())) {
            SpkArtifactDto artifact = packages.find(source.getArtifactId(),
                false);
            if (eligible(artifact)) result.add(status(source, artifact, null));
        }
        return result;
    }

    @Override
    public Selection select(String packageId,
        String artifactId,
        boolean create) {
        return issue(new DsmAcceptanceSourceDo(),
            packageId,
            artifactId,
            create,
            DsmTarget.DEFAULT,
            targetPolicy.acceptanceFirmware());
    }

    @Override
    public Selection selectDevice(String deviceId,
        String packageId,
        String artifactId,
        boolean create) {
        DeviceDto device = devices.get(deviceId);
        DeviceSnapshotDto snapshot = device.snapshot();
        if (!device.freshForAcceptance(System.currentTimeMillis())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_TARGET_INVALID);
        }
        DsmTarget target = DsmTarget.device(snapshot.model(),
            snapshot.architecture());
        if (target == null ||
            snapshot.dsmVersion() == null ||
            !snapshot
                .dsmVersion()
                .matches("(?:[7-9]|[1-9][0-9]{1,2})[.][0-9]{1,3}-[0-9]{1,10}")) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_TARGET_INVALID);
        }
        DsmAcceptanceSourceDo source = new DsmAcceptanceSourceDo();
        source.setDeviceId(device.id());
        source.setModel(snapshot.model());
        source.setArchitecture(snapshot.architecture());
        source.setDsmVersion(snapshot.dsmVersion());
        return issue(source,
            packageId,
            artifactId,
            create,
            target,
            snapshot.dsmVersion());
    }

    private Selection issue(DsmAcceptanceSourceDo source,
        String packageId,
        String artifactId,
        boolean create,
        DsmTarget target,
        String firmware) {
        if (baseUrl.isBlank()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }
        SpkArtifactDto artifact = packages.find(artifactId, false);
        sourcePolicy.requireAllowed(artifact, null);
        if (!packageId.equals(artifact.getPackageId()) ||
            !eligible(artifact) ||
            repository
                .acceptanceCatalog(artifact,
                    packages.verificationFile(artifactId),
                    firmware,
                    baseUrl,
                    "",
                    target)
                .packages()
                .isEmpty()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }

        Instant now = Instant.now();
        source.setPackageId(packageId);
        source.setArtifactId(artifactId);
        if (!create) {
            DsmAcceptanceSourceDo selected =
                source.getDeviceId() == null
                    ? sources.selectArtifact(packageId,
                          artifactId,
                          now.toEpochMilli())
                    : sources.switchDeviceArtifact(source, now.toEpochMilli());
            if (selected == null) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_EXPIRED);
            }
            return status(selected, artifact, null);
        }

        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        source.setTokenHash(hash(token));
        source.setExpiresAt(now.plus(VALIDITY).toEpochMilli());
        int saved =
            source.getDeviceId() == null
                ? sources.replaceSource(source)
                : sources.replaceDeviceSource(source);
        if (saved == 0) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ACCEPTANCE_SOURCE_INVALID);
        }
        return status(source, artifact, url(token));
    }

    @Override
    public void revokeDevice(String deviceId, String packageId) {
        sources.revokeDevice(deviceId, packageId);
    }

    @Override
    public void revoke(String packageId) {
        sources.deleteById(packageId);
    }

    @Override
    public DsmRepositoryVo catalog(String token,
        String firmware,
        String language,
        DsmTarget target) {
        DsmAcceptanceSourceDo source = requireSource(token);
        DsmTarget expected =
            source.getDeviceId() == null
                ? DsmTarget.DEFAULT
                : DsmTarget.device(source.getModel(), source.getArchitecture());
        if (firmware == null ||
            expected == null ||
            !expected.equals(target) ||
            (source.getDeviceId() != null &&
                !firmware.equals(source.getDsmVersion()))) {
            return new DsmRepositoryVo(List.of());
        }
        Download download = requireArtifact(source, source.getArtifactId());
        return repository.acceptanceCatalog(download.artifact(),
            download.file(),
            firmware,
            url(token),
            language,
            target);
    }

    @Override
    public Download download(String token,
        String artifactId,
        RequestTarget request) {
        DsmAcceptanceSourceDo source = requireSource(token);
        if (source.getDeviceId() != null &&
            !request.accepts(source.getModel(),
                source.getArchitecture(),
                source.getDsmVersion())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        return requireArtifact(source, artifactId);
    }

    private DsmAcceptanceSourceDo requireSource(String token) {
        if (baseUrl.isBlank() || !token.matches("[0-9a-f]{64}")) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        long now = Instant.now().toEpochMilli();
        String digest = hash(token);
        DsmAcceptanceSourceDo source = sources.activeForToken(digest, now);
        if (source != null) return source;
        source = sources.selectOne(Wrappers.<DsmAcceptanceSourceDo>lambdaQuery()
                .eq(DsmAcceptanceSourceDo::getTokenHash, digest)
                .gt(DsmAcceptanceSourceDo::getExpiresAt, now));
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
        try {
            sourcePolicy.requireAllowed(artifact, null);
            return new Download(artifact,
                packages.verificationFile(artifactId));
        } catch (SigningException blocked) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        } catch (ArtifactException rejected) {
            if (!ArtifactErrorCode.SPK_SOURCE_BLOCKED.getCode().equals(rejected.getErrorCode())) throw rejected;
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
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
            url,
            source.getDeviceId(),
            source.getModel(),
            source.getArchitecture(),
            source.getDsmVersion());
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

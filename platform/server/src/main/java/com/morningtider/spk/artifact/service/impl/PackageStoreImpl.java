package com.morningtider.spk.artifact.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.dto.SpkPublicationEventDto;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.entity.SpkPackageCategoryDo;
import com.morningtider.spk.artifact.entity.SpkPublicationEventDo;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.mapper.SpkPackageCategoryMapper;
import com.morningtider.spk.artifact.mapper.SpkPublicationEventMapper;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkArtifactDoService;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 安装包文件与发布状态的业务服务。
 * 文件先校验再入库，发布文件不得按原版本覆盖。
 */
@Service
public class PackageStoreImpl implements PackageStore {

    @Resource
    private PlatformWebhookService webhook;

    @Resource
    private SpkArtifactDoService artifactService;

    @Resource
    private DsmArtifactIndex artifactIndex;

    @Resource
    private SpkPublicationEventMapper publicationEvents;

    @Resource
    private SpkPackageCategoryMapper packageCategories;

    @Resource
    private SpkArtifactMapper artifactMapper;

    @Resource
    private SpkRuntimeCheckMapper runtimeChecks;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private PlatformEventService platformEvents;

    @Value("${platform.archive-recovery-days}")
    private int archiveRecoveryDays;

    @Value("${platform.storage}")
    private String storageDirectory;

    @Value("${platform.private-package-ids:}")
    private String configuredPrivatePackages;

    private Path storage;
    private Set<String> privatePackages;

    /**
     * 启动时确认安装包存储目录可用。
     *
     * @throws IOException 无法创建存储目录时抛出
     */
    @PostConstruct
    public void initializeStorage() throws IOException {
        if (archiveRecoveryDays < 1 || archiveRecoveryDays > 3650) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RECOVERY_WINDOW_INVALID);
        }
        privatePackages = Arrays.stream(configuredPrivatePackages.split(","))
            .map(String::strip)
            .filter(id -> !id.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
        if (privatePackages
                .stream()
                .anyMatch(id -> !id.matches("[A-Za-z0-9_.-]{1,128}"))) {
            throw new IllegalArgumentException("SPK_PRIVATE_PACKAGE_IDS must contain comma-separated package identifiers");
        }
        storage = Path.of(storageDirectory).toAbsolutePath();
        Files.createDirectories(storage);
    }

    /**
     * 查询安装包；公开目录仅返回已发布记录。
     */
    @Override
    public List<SpkArtifactDto> list(boolean publishedOnly) {
        Map<String, String> categories = packageCategories
            .selectList(null)
            .stream()
            .collect(Collectors.toMap(SpkPackageCategoryDo::getPackageId,
                    SpkPackageCategoryDo::getCategory));
        return artifactService
            .lambdaQuery()
            .eq(publishedOnly, SpkArtifactDo::getState, "PUBLISHED")
            .notIn(publishedOnly && !privatePackages.isEmpty(),
                SpkArtifactDo::getPackageId,
                privatePackages)
            .orderByDesc(SpkArtifactDo::getCreatedAt)
            .list()
            .stream()
            .map(record -> {
                SpkArtifactDto artifact = SpkArtifactDto.from(record);
                artifact.setPublicReleaseBlocked(privatePackages.contains(record.getPackageId()));
                artifact.setCategory(categories.get(artifact.getPackageId()));
                return artifact;
            })
            .toList();
    }

    @Override
    public List<SpkArtifactDto> listForAdmin() {
        List<SpkArtifactDto> artifacts = list(false);
        Map<String, List<String>> sources = artifactMapper
            .sources()
            .stream()
            .collect(Collectors.groupingBy(SpkArtifactMapper.Source::artifactId,
                    Collectors.mapping(SpkArtifactMapper.Source::kind,
                        Collectors.toList())));
        for (SpkArtifactDto artifact : artifacts) {
            artifact.setSources(sources.getOrDefault(artifact.getId(), List.of()));
            try {
                Map<String, String> info = artifactInfo(artifact);
                artifact.setMaintainer(info.get("maintainer"));
                artifact.setDescription(packageDescription(info));
            } catch (IOException exception) {
                // 已清理或无法读取的安装包仍保留在后台列表中。
            }
        }
        return artifacts;
    }

    /**
     * 校验并暂存上传包，同内容重复上传返回已有记录。
     */
    @Override
    public SpkArtifactDto upload(MultipartFile file) throws Exception {
        SpkArtifactDto artifact = upload(file, null);
        artifactMapper.recordManualUpload(artifact.getId());
        return artifact;
    }

    @Override
    public SpkArtifactDto upload(MultipartFile file,
        String expectedVersion) throws Exception {
        Path temp = Files.createTempFile(storage, "upload-", ".tmp");
        try {
            file.transferTo(temp);
            return store(temp, null, expectedVersion);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public SpkArtifactDto importFile(Path file,
        String expectedSha256) throws Exception {
        Path temp = Files.createTempFile(storage, "import-", ".tmp");
        try {
            Files.copy(file, temp, StandardCopyOption.REPLACE_EXISTING);
            return store(temp, expectedSha256, null);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private SpkArtifactDto store(Path temp,
        String expectedSha256,
        String expectedVersion) throws Exception {
        Map<String, String> info;
        try {
            info = SpkInspector.inspect(temp);
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_READ_FAILED,
                exception);
        }
        if (expectedVersion != null &&
            !expectedVersion.equals(info.get("version"))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_BUILD_VERSION_MISMATCH);
        }
        String sha = sha256(temp);
        if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(sha)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        String id = UUID.randomUUID().toString();
        synchronized (this) {
            SpkArtifactDo existing = artifactService
                .lambdaQuery()
                .eq(SpkArtifactDo::getPackageId, info.get("package"))
                .eq(SpkArtifactDo::getVersion, info.get("version"))
                .eq(SpkArtifactDo::getArch, info.get("arch"))
                .one();
            if (existing != null) {
                if ("PURGING".equals(existing.getState()) ||
                    "PURGED".equals(existing.getState())) {
                    throw new ArtifactException(ArtifactErrorCode.SPK_VERSION_CONFLICT);
                }
                if (existing.getSha256().equals(sha)) {
                    if ("ARCHIVED".equals(existing.getState())) {
                        throw new ArtifactException(ArtifactErrorCode.SPK_ARCHIVED);
                    }
                    return SpkArtifactDto.from(existing);
                }
                throw new ArtifactException(ArtifactErrorCode.SPK_VERSION_CONFLICT);
            }
            Path target = storage.resolve(id + ".spk");
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            try {
                SpkArtifactDo artifact = new SpkArtifactDo();
                artifact.setId(id);
                artifact.setPackageId(info.get("package"));
                artifact.setVersion(info.get("version"));
                artifact.setArch(info.get("arch"));
                artifact.setDisplayName(info.getOrDefault("displayname", info.get("package")));
                artifact.setSha256(sha);
                artifact.setSizeBytes(Files.size(target));
                artifact.setState("DRAFT");
                artifact.setCreatedAt(Instant.now().toString());
                artifactService.save(artifact);
            } catch (RuntimeException failure) {
                Files.deleteIfExists(target);
                throw failure;
            }
        }
        return find(id, false);
    }

    private String sha256(Path file)
        throws IOException, NoSuchAlgorithmException
    {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (DigestInputStream input = new DigestInputStream(Files.newInputStream(file),
                digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * 根据标识查询记录，公开下载必须检查发布状态。
     */
    @Override
    public SpkArtifactDto find(String id, boolean published) {
        SpkArtifactDo artifact = artifactService.getById(id);
        if (artifact == null ||
            (published &&
                (!"PUBLISHED".equals(artifact.getState()) ||
                    privatePackages.contains(artifact.getPackageId())))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        SpkArtifactDto result = SpkArtifactDto.from(artifact);
        result.setPublicReleaseBlocked(privatePackages.contains(artifact.getPackageId()));
        return result;
    }

    @Override
    public List<SpkArtifactDto> retentionCandidates(int minimumAgeDays) {
        return artifactMapper
            .retentionCandidates(retentionCutoff(minimumAgeDays))
            .stream()
            .map(SpkArtifactDto::from)
            .toList();
    }

    @Override
    @Transactional
    public void archiveCandidate(String id, int minimumAgeDays, String actor) {
        String cutoff = retentionCutoff(minimumAgeDays);
        if (artifactMapper.archiveCandidate(id, cutoff) != 1) {
            throw new ArtifactException(ArtifactErrorCode.SPK_STATE_CONFLICT);
        }
        recordStateChange(id, "DRAFT", "ARCHIVED", actor);
    }

    @Override
    public void purgeArchived(String id, String actor) {
        boolean cleanupRequired = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                String current = find(id, false).getState();
                if ("PURGED".equals(current)) {
                    return false;
                }
                if (!"PURGING".equals(current)) {
                    if (artifactMapper.claimPurge(id,
                            archiveRecoveryCutoff()) != 1) {
                        throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_INELIGIBLE);
                    }
                    recordStateChange(id, "ARCHIVED", "PURGING", actor);
                }
                return true;
            }));
        if (!cleanupRequired) {
            return;
        }
        Path artifactFile = storage.resolve(id + ".spk");
        try {
            Files.deleteIfExists(artifactFile);
            Files.deleteIfExists(artifactFile.resolveSibling(artifactFile.getFileName() + ".dsm-v1.json"));
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_FAILED,
                exception);
        }
        transactionTemplate.executeWithoutResult(status -> {
            boolean updated = artifactService
                .lambdaUpdate()
                .eq(SpkArtifactDo::getId, id)
                .eq(SpkArtifactDo::getState, "PURGING")
                .set(SpkArtifactDo::getState, "PURGED")
                .update();
            if (updated) {
                recordStateChange(id, "PURGING", "PURGED", actor);
            }
        });
    }

    private String archiveRecoveryCutoff() {
        return Instant.now()
            .minus(archiveRecoveryDays, ChronoUnit.DAYS)
            .toString();
    }

    private String retentionCutoff(int minimumAgeDays) {
        if (minimumAgeDays < 1 || minimumAgeDays > 3650) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RETENTION_INVALID);
        }
        return Instant.now().minus(minimumAgeDays, ChronoUnit.DAYS).toString();
    }

    /**
     * 人工变更发布状态，不代表实机验证已经通过。
     */
    @Override
    public void state(String id, String state, String actor) {
        if ("APPROVED".equals(state)) {
            SpkArtifactDto artifact = find(id, false);
            if (state.equals(artifact.getState())) {
                return;
            }
            if (!canTransition(artifact.getState(), state)) {
                throw new ArtifactException(ArtifactErrorCode.SPK_STATE_CONFLICT);
            }
            verifyArtifactFile(artifact);
        }
        transactionTemplate.executeWithoutResult(status ->
            transition(id, state, actor));
    }

    @Override
    public boolean publishVerified(String id, String firmware, String actor) {
        return Boolean.TRUE.equals(transactionTemplate.execute(transaction -> {
                SpkArtifactDto artifact = find(id, false);
                if (artifact.isPublicReleaseBlocked() ||
                    automaticPublicationPaused(artifact.getPackageId()) ||
                    !List.of("DRAFT", "APPROVED").contains(artifact.getState())) {
                    return false;
                }
                SpkRuntimeCheckDo latest = runtimeChecks.selectOne(Wrappers.lambdaQuery(SpkRuntimeCheckDo.class)
                        .eq(SpkRuntimeCheckDo::getArtifactId, id)
                        .eq(SpkRuntimeCheckDo::getSha256, artifact.getSha256())
                        .eq(SpkRuntimeCheckDo::getFirmware, firmware)
                        .last("ORDER BY rowid DESC LIMIT 1"));
                if (latest == null || !"PASSED".equals(latest.getResult())) {
                    return false;
                }
                if ("DRAFT".equals(artifact.getState())) {
                    transition(id, "APPROVED", actor);
                }
                transition(id, "PUBLISHED", actor);
                return true;
            }));
    }

    @Override
    public boolean automaticPublicationPaused(String packageId) {
        return artifactMapper.automaticPublicationHold(packageId) != 0;
    }

    @Override
    @Transactional
    public void pauseAutomaticPublication(String packageId, String actor) {
        artifactMapper.holdAutomaticPublication(packageId,
            actor,
            Instant.now().toString());
        platformEvents.record("PACKAGE",
            packageId,
            "AUTO_PUBLICATION_HELD",
            null);
    }

    @Override
    @Transactional
    public void resumeAutomaticPublication(String packageId) {
        if (artifactMapper.clearAutomaticPublicationHold(packageId) != 0) {
            platformEvents.record("PACKAGE",
                packageId,
                "AUTO_PUBLICATION_RESUMED",
                null);
        }
    }

    private Map<String, String> artifactInfo(SpkArtifactDto artifact) throws IOException {
        return artifactIndex
            .read(storage.resolve(artifact.getId() + ".spk"),
                artifact.getSha256())
            .info();
    }

    private String packageDescription(Map<String, String> info) {
        String localized = info.getOrDefault("description_chs", "");
        return localized.isBlank() ? info.get("description") : localized;
    }

    private void verifyArtifactFile(SpkArtifactDto artifact) {
        Path path = storage.resolve(artifact.getId() + ".spk");
        try {
            if (Files.size(path) != artifact.getSizeBytes() ||
                !artifact.getSha256().equals(sha256(path))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
            }
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }
    }

    private void transition(String id, String state, String actor) {
        SpkArtifactDto artifact = find(id, false);
        if ("PUBLISHED".equals(state) && artifact.isPublicReleaseBlocked()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PRIVATE_PACKAGE);
        }
        String previous = artifact.getState();
        if (previous.equals(state)) {
            return;
        }
        if (!canTransition(previous, state)) {
            ArtifactErrorCode error =
                "PUBLISHED".equals(state) && "DRAFT".equals(previous)
                    ? ArtifactErrorCode.SPK_REVIEW_REQUIRED
                    : ArtifactErrorCode.SPK_STATE_CONFLICT;
            throw new ArtifactException(error);
        }
        if ("PUBLISHED".equals(state)) {
            verifyArtifactFile(artifact);
        }
        if ("ARCHIVED".equals(previous) &&
            artifactMapper.recoverable(id, archiveRecoveryCutoff()) != 1) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RESTORE_EXPIRED);
        }
        boolean updated = artifactService
            .lambdaUpdate()
            .eq(SpkArtifactDo::getId, id)
            .eq(SpkArtifactDo::getState, previous)
            .set(SpkArtifactDo::getState, state)
            .update();
        if (!updated) {
            throw new ArtifactException(ArtifactErrorCode.SPK_STATE_CONFLICT);
        }

        recordStateChange(id, previous, state, actor);
    }

    private boolean canTransition(String previous, String next) {
        return switch (previous) {
            case "DRAFT", "WITHDRAWN" -> "APPROVED".equals(next);
            case "APPROVED", "UNLISTED" -> "PUBLISHED".equals(next);
            case "PUBLISHED" -> "UNLISTED".equals(next) ||
                "WITHDRAWN".equals(next);
            case "ARCHIVED" -> "DRAFT".equals(next);
            default -> false;
        };
    }

    // prettier-ignore
    private void recordStateChange(String id
            , String previous
            , String state
            , String actor) {
        SpkPublicationEventDo event = new SpkPublicationEventDo();
        event.setId(UUID.randomUUID().toString());
        event.setArtifactId(id);
        event.setPreviousState(previous);
        event.setNewState(state);
        event.setActor(actor);
        event.setOccurredAt(Instant.now().toString());
        publicationEvents.insert(event);
        webhook.enqueue(new PlatformWebhookEventDto(event.getId(), "PACKAGE", id, state,
            null, Instant.parse(event.getOccurredAt()).toEpochMilli()));
    }

    /**
     * 获取允许公开下载的文件路径。
     */
    @Override
    public Path file(String id) {
        find(id, true);
        return storage.resolve(id + ".spk");
    }

    @Override
    public Path verificationFile(String id) {
        SpkArtifactDto artifact = find(id, false);
        if (List.of("ARCHIVED", "PURGING", "PURGED").contains(artifact.getState())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_STATE_CONFLICT);
        }
        verifyArtifactFile(artifact);
        return storage.resolve(id + ".spk");
    }

    @Override
    public SpkCompatibilityDto compatibility(String id) {
        SpkArtifactDto artifact = find(id, false);
        try {
            Map<String, String> info = artifactInfo(artifact);
            return new SpkCompatibilityDto(info.get("os_min_ver"),
                info.get("os_max_ver"),
                info.get("model"),
                info.get("exclude_model"),
                info.get("exclude_arch"),
                info.get("maintainer"),
                packageDescription(info));
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_METADATA_UNAVAILABLE,
                exception);
        }
    }

    @Override
    public void categorize(String id, String category) {
        String packageId = find(id, false).getPackageId();
        String normalized = category.strip();
        if (normalized.length() > 40 ||
            normalized.chars().anyMatch(Character::isISOControl)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_CATEGORY_INVALID);
        }
        if (normalized.isEmpty()) {
            packageCategories.deleteById(packageId);
        } else {
            packageCategories.saveCategory(packageId, normalized);
        }
    }

    /**
     * 按时间从新到旧查询发布审计记录。
     */
    @Override
    public List<SpkPublicationEventDto> publicationHistory(String id) {
        find(id, false);
        return publicationEvents
            .selectList(Wrappers.<SpkPublicationEventDo>lambdaQuery()
                    .eq(SpkPublicationEventDo::getArtifactId, id)
                    .orderByDesc(SpkPublicationEventDo::getOccurredAt)
                    .orderByDesc(SpkPublicationEventDo::getId))
            .stream()
            .map(event ->
                new SpkPublicationEventDto(event.getPreviousState(),
                    event.getNewState(),
                    event.getActor(),
                    event.getOccurredAt()))
            .toList();
    }
}

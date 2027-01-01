package com.morningtider.spk.artifact.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.component.PublicationTargets;
import com.morningtider.spk.artifact.component.SpkAcceptanceRelease;
import com.morningtider.spk.artifact.component.SpkReleaseDependencies;
import com.morningtider.spk.artifact.component.SpkReleaseEvidence;
import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkArtifactPageDto;
import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.dto.SpkDsmPresentationDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkLegacyEvidence;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.dto.SpkPublicationEventDto;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.entity.SpkPackageCategoryDo;
import com.morningtider.spk.artifact.entity.SpkPublicationEventDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.mapper.SpkPackageCategoryMapper;
import com.morningtider.spk.artifact.mapper.SpkPublicationEventMapper;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper.LatestResult;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkArtifactDoService;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.mapper.DsmAcceptanceSourceMapper;
import com.morningtider.spk.signing.service.SpkSigningService;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.sqlite.Collation;
import org.sqlite.SQLiteConnection;

/**
 * 安装包文件与发布状态的业务服务。
 * 文件先校验再入库，发布文件不得按原版本覆盖。
 */
@Service
public class PackageStoreImpl implements PackageStore {

    private static final Logger LOG = LoggerFactory.getLogger(PackageStoreImpl.class);

    @Resource
    @Lazy
    private SpkSigningService signing;

    @Resource
    @Lazy
    private WorkflowMatrix matrix;

    @Lazy
    @Resource
    private SpkAcceptanceRelease acceptanceRelease;

    @Lazy
    @Resource
    private SpkReleaseEvidence releaseEvidence;

    @Resource
    @Lazy
    private SpkReleaseDependencies releaseDependencies;

    @Resource
    private SpkUpgradeRelease upgradeRelease;

    @Resource
    private JdbcTemplate jdbc;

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
    private ReleaseChannelMapper releaseChannels;

    @Resource
    private DsmAcceptanceSourceMapper acceptanceSources;

    @Resource
    private SpkSourceService sourcePolicy;

    @Resource
    private SpkArtifactMapper artifactMapper;

    @Resource
    private SpkRuntimeCheckMapper runtimeChecks;

    @Resource
    private PublicationTargets publicationTargets;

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

    @Resource
    private PlatformSettingsService automationPolicy;

    private Set<String> protectedPackages() {
        Set<String> ids = new HashSet<>(privatePackages);
        ids.addAll(automationPolicy.automation().protectedIds());
        return ids;
    }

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
        return list(publishedOnly, null);
    }

    @Override
    public List<SpkArtifactDto> publishedVersions(String packageId) {
        return list(true, packageId);
    }

    private List<SpkArtifactDto> list(boolean publishedOnly, String packageId) {
        Set<String> excluded = protectedPackages();
        List<SpkArtifactDto> items = toArtifacts(artifactService
                .lambdaQuery()
                .eq(publishedOnly, SpkArtifactDo::getState, "PUBLISHED")
                .eq(packageId != null, SpkArtifactDo::getPackageId, packageId)
                .notIn(publishedOnly && !excluded.isEmpty(),
                    SpkArtifactDo::getPackageId,
                    excluded)
                .orderByDesc(SpkArtifactDo::getCreatedAt)
                .orderByDesc(SpkArtifactDo::getId)
                .list());
        if (!publishedOnly || !signing.enabled()) return items;
        return items.stream().filter(signing::available).toList();
    }

    private List<SpkArtifactDto> toArtifacts(List<SpkArtifactDo> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> excluded = protectedPackages();
        List<String> packageIds = rows
            .stream()
            .map(SpkArtifactDo::getPackageId)
            .distinct()
            .toList();
        List<SpkPackageCategoryDo> rowsWithCategories =
            packageIds.size() <= 100
                ? packageCategories.selectByIds(packageIds)
                : packageCategories.selectList(null);
        Map<String, String> categories = rowsWithCategories
            .stream()
            .collect(Collectors.toMap(SpkPackageCategoryDo::getPackageId,
                    SpkPackageCategoryDo::getCategory));
        return rows
            .stream()
            .map(record -> {
                SpkArtifactDto artifact = SpkArtifactDto.from(record);
                artifact.setPublicReleaseBlocked("VERIFICATION_ONLY".equals(record.getState()) ||
                        excluded.contains(record.getPackageId()));
                artifact.setCategory(categories.get(record.getPackageId()));
                return artifact;
            })
            .toList();
    }

    @Override
    public List<SpkArtifactDto> listForAdmin() {
        return withSources(list(false), null);
    }

    @Override
    public Set<String> reservedPackageIds() {
        Set<String> ids = protectedPackages();
        ids.addAll(artifactMapper.reservedPackageIds());
        ids.addAll(sourcePolicy.reservedPackages());
        return ids;
    }

    @Override
    public List<String> packageIds() {
        return artifactMapper.packageIds();
    }

    @Override
    @Transactional(readOnly = true)
    public SpkArtifactPageDto pageForAdmin(int page,
        int pageSize,
        String queue,
        boolean grouped,
        String packageId,
        String keyword,
        String state,
        boolean manual) {
        if (page < 1 ||
            pageSize < 1 ||
            pageSize > 100 ||
            !List.of("", "pending", "review", "publish").contains(queue)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PAGE_INVALID);
        }
        String query = keyword.strip();
        List<String> privateIds = List.copyOf(protectedPackages());
        long reviewing = artifactMapper.countAdmin("review",
            privateIds,
            null,
            "",
            "",
            false,
            false);
        long publishing = artifactMapper.countAdmin("publish",
            privateIds,
            null,
            "",
            "",
            false,
            false);
        long total = artifactMapper.countAdmin(queue,
            privateIds,
            packageId,
            query,
            state,
            manual,
            grouped);
        if (grouped || packageId != null) {
            jdbc.execute((ConnectionCallback<Void>) connection -> {
                    Collation.create(connection.unwrap(SQLiteConnection.class),
                        "SPK_VERSION",
                        new Collation() {
                            @Override
                            protected int xCompare(String left, String right) {
                                return SpkVersion.newestFirst(left, right);
                            }
                        });
                    return null;
                });
        }
        ListPage<SpkArtifactDo> result = ListPage.read(page,
            pageSize,
            total,
            (offset, limit) ->
                artifactMapper.pageAdmin(queue,
                    privateIds,
                    packageId,
                    query,
                    state,
                    manual,
                    grouped,
                    offset,
                    limit));
        List<SpkArtifactDo> records = result.items();
        Map<String, Long> versionCounts = new LinkedHashMap<>();
        if (grouped && !records.isEmpty()) {
            List<String> groupIds = records
                .stream()
                .map(SpkArtifactDo::getPackageId)
                .toList();
            for (SpkArtifactMapper.VersionCount item : artifactMapper.versionCounts(queue,
                privateIds,
                packageId,
                query,
                state,
                manual,
                groupIds)) {
                versionCounts.put(item.packageId(), item.versionCount());
            }
        }
        List<SpkArtifactDto> items = toArtifacts(records);
        List<String> ids = items.stream().map(SpkArtifactDto::getId).toList();
        String targetFirmware = queue.isEmpty()
            ? null
            : automationPolicy.acceptanceFirmware();
        Map<String, String> latestResults =
            queue.isEmpty() || ids.isEmpty()
                ? Map.of()
                : runtimeChecks
                      .latestResults(ids, targetFirmware)
                      .stream()
                      .collect(Collectors.toMap(LatestResult::artifactId,
                              LatestResult::result));
        return new SpkArtifactPageDto(withSources(items, ids),
            total,
            result.page(),
            result.pageSize(),
            reviewing,
            publishing,
            queue.isEmpty() ? null : targetFirmware,
            latestResults,
            items
                .stream()
                .filter(item -> versionCounts.containsKey(item.getPackageId()))
                .collect(Collectors.toMap(SpkArtifactDto::getPackageId, item ->
                        versionCounts.get(item.getPackageId()))));
    }

    @Override
    public SpkArtifactDto adminArtifact(String id) {
        SpkArtifactDto artifact = find(id, false);
        SpkPackageCategoryDo category = packageCategories.selectById(artifact.getPackageId());
        artifact.setCategory(category == null ? null : category.getCategory());
        return withSources(List.of(artifact), List.of(id)).getFirst();
    }

    @Override
    public List<SpkArtifactDto> versionsForAdmin(String packageId) {
        List<SpkArtifactDto> versions = list(false, packageId);
        return withSources(versions,
            versions.stream().map(SpkArtifactDto::getId).toList());
    }

    private List<SpkArtifactDto> withSources(List<SpkArtifactDto> artifacts,
        List<String> ids) {
        if (artifacts.isEmpty()) {
            return artifacts;
        }
        Map<String, SpkArtifactMapper.Source> sources = artifactMapper
            .sources(ids)
            .stream()
            .collect(Collectors.toMap(SpkArtifactMapper.Source::artifactId,
                    source -> source));
        for (SpkArtifactDto artifact : artifacts) {
            SpkArtifactMapper.Source source = sources.get(artifact.getId());
            if (source != null && source.kind() != null) {
                artifact.setSources(List.of(source.kind()));
                continue;
            }
            artifact.setSources(List.of("UNKNOWN"));
            if (source != null &&
                (source.manualUpload() || source.taskId() != null)) {
                artifact.setLegacyEvidence(new SpkLegacyEvidence(source.manualUpload(),
                        source.taskId(),
                        source.commitSha()));
            }
        }
        return artifacts;
    }

    /**
     * 校验并暂存上传包，同内容重复上传返回已有记录。
     */
    @Override
    public SpkArtifactDto upload(MultipartFile file,
        String actor) throws Exception {
        try (PreparedSpk prepared = prepare(file, null)) {
            return transactionTemplate.execute(status ->
                storePrepared(prepared, SpkOriginInput.manual(actor)));
        }
    }

    @Override
    public PreparedSpk prepare(MultipartFile file,
        String expectedVersion) throws Exception {
        Path temp = Files.createTempFile(storage, "upload-", ".tmp");
        try {
            file.transferTo(temp);
            return inspect(temp, null, expectedVersion);
        } catch (Exception failure) {
            Files.deleteIfExists(temp);
            throw failure;
        }
    }

    @Override
    public SpkArtifactDto importFile(Path file,
        String expectedSha256,
        SpkOriginInput origin) throws Exception {
        Path temp = Files.createTempFile(storage, "import-", ".tmp");
        try {
            Files.copy(file, temp, StandardCopyOption.REPLACE_EXISTING);
            PreparedSpk prepared = inspect(temp, expectedSha256, null);
            return transactionTemplate.execute(status ->
                storePrepared(prepared, origin));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private PreparedSpk inspect(Path temp,
        String expectedSha256,
        String expectedVersion) throws IOException, NoSuchAlgorithmException {
        SpkInspector.PackageInfo metadata;
        try {
            metadata = SpkInspector.inspectForStorage(temp);
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_READ_FAILED,
                exception);
        }
        if (expectedVersion != null &&
            !expectedVersion.equals(metadata.fields().get("version"))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_BUILD_VERSION_MISMATCH);
        }
        String sha = sha256(temp);
        if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(sha)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return new PreparedSpk(temp,
            metadata.fields(),
            metadata.content(),
            sha,
            Files.size(temp));
    }

    @Override
    public SpkArtifactDto storePrepared(PreparedSpk prepared,
        SpkOriginInput origin) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("保存安装包需要数据库事务");
        }
        Map<String, String> info = prepared.info();
        SpkArtifactDo existing = artifactService
            .lambdaQuery()
            .eq(SpkArtifactDo::getPackageId, info.get("package"))
            .eq(SpkArtifactDo::getVersion, info.get("version"))
            .eq(SpkArtifactDo::getArch, info.get("arch"))
            .one();
        if (existing != null) {
            if (!existing.getSha256().equals(prepared.sha256()) ||
                List.of("PURGING", "PURGED", "DELETING").contains(existing.getState())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_VERSION_CONFLICT);
            }
            if ("ARCHIVED".equals(existing.getState())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ARCHIVED);
            }
            SpkArtifactDto duplicate = SpkArtifactDto.from(existing);
            sourcePolicy.record(duplicate, origin, false);
            // 重复入库不能将未签名、已被替换或证书撤销的历史包重新签发。
            if (signing.enabled()) verifyArtifactFile(duplicate);
            return duplicate;
        }

        SpkArtifactDo artifact = new SpkArtifactDo();
        artifact.setId(UUID.randomUUID().toString());
        artifact.setPackageId(info.get("package"));
        artifact.setVersion(info.get("version"));
        artifact.setArch(info.get("arch"));
        artifact.setDisplayName(info.getOrDefault("displayname", info.get("package")));
        artifact.setSha256(prepared.sha256());
        artifact.setSizeBytes(prepared.size());
        boolean verificationOnly = "yes".equals(info.get("sspks_verification_only"));
        artifact.setState(verificationOnly ? "VERIFICATION_ONLY" : "DRAFT");
        artifact.setCreatedAt(Instant.now().toString());
        SpkCompatibilityDto compatibility = SpkCompatibilityDto.fromInfo(info);
        artifact.setMaintainer(compatibility.maintainer());
        artifact.setDescription(compatibility.description());
        artifact.setMinimumDsm(compatibility.minimumDsm());
        artifact.setMaximumDsm(compatibility.maximumDsm());
        artifact.setModels(compatibility.models());
        artifact.setExcludedModels(compatibility.excludedModels());
        artifact.setExcludedArchitectures(compatibility.excludedArchitectures());
        artifactService.save(artifact);
        SpkSourceService.Intake intake = sourcePolicy.record(SpkArtifactDto.from(artifact),
            origin,
            true);
        if ("MANUAL".equals(origin.kind())) artifactMapper.recordManualUpload(artifact.getId());

        Path target = storage.resolve(artifact.getId() + ".spk");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        try {
                            Files.deleteIfExists(target);
                        } catch (IOException failure) {
                            LOG.warn("无法清理未提交的安装包 {}",
                                artifact.getId(),
                                failure);
                        }
                    }
                }
            });
        try {
            Files.move(prepared.file(), target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_READ_FAILED,
                exception);
        }
        SpkArtifactDto saved = find(artifact.getId(), false);
        if (verificationOnly ||
            intake == SpkSourceService.Intake.RESTRICTED_DRAFT) {
            verifyContents(saved);
        } else if (signing.enabled()) {
            SpkFileVerification snapshot = verifyContents(saved);
            signing.signOnIngest(saved);
            requireVerification(saved, snapshot);
        }
        return saved;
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
        Set<String> excluded = protectedPackages();
        SpkArtifactDo artifact = artifactService.getById(id);
        if (artifact == null ||
            (published &&
                (!"PUBLISHED".equals(artifact.getState()) ||
                    excluded.contains(artifact.getPackageId())))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        SpkArtifactDto result = SpkArtifactDto.from(artifact);
        if (published && !signing.available(result)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        result.setPublicReleaseBlocked("VERIFICATION_ONLY".equals(artifact.getState()) ||
                excluded.contains(artifact.getPackageId()));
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
    public void purge(String id,
        String actor,
        Predicate<SpkArtifactDto> publishedPurgeAllowed) {
        SpkArtifactDto artifact = find(id, false);
        if ("PURGED".equals(artifact.getState())) {
            return;
        }
        if ("PURGING".equals(artifact.getState())) {
            String origin = artifactMapper.purgeOrigin(id);
            if (!"ARCHIVED".equals(origin) &&
                (!"PUBLISHED".equals(origin) ||
                    artifact.isPublicReleaseBlocked() ||
                    !publishedPurgeAllowed.test(artifact))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_INELIGIBLE);
            }
        } else {
            transactionTemplate.executeWithoutResult(status -> {
                if (artifactMapper.claimPurge(id, archiveRecoveryCutoff()) != 1) {
                    throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_INELIGIBLE);
                }
                recordStateChange(id, "ARCHIVED", "PURGING", actor);
            });
        }
        deleteArtifactFiles(id);
        transactionTemplate.executeWithoutResult(status -> {
            boolean updated = artifactService
                .lambdaUpdate()
                .eq(SpkArtifactDo::getId, id)
                .eq(SpkArtifactDo::getState, "PURGING")
                .set(SpkArtifactDo::getState, "PURGED")
                .update();
            if (updated) {
                recordStateChange(id, "PURGING", "PURGED", actor);
                artifactMapper.clearUnusedRetention(artifact.getPackageId());
            }
        });
    }

    @Override
    public void deleteUnpublished(String id) {
        boolean pending = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                SpkArtifactDo record = artifactService.getById(id);
                if (record == null) return false;
                if ("DELETING".equals(record.getState())) return true;
                if (artifactMapper.claimDeletion(id) != 1) {
                    throw new ArtifactException(switch (artifactMapper.deletionBlocker(id)) {
                            case PUBLISHED -> ArtifactErrorCode.SPK_DELETE_PUBLISHED;
                            case CHANNEL -> ArtifactErrorCode.SPK_DELETE_CHANNEL;
                            case SOURCE -> ArtifactErrorCode.SPK_DELETE_SOURCE;
                            case BUILD -> ArtifactErrorCode.SPK_DELETE_BUILD;
                            case ACCEPTANCE -> ArtifactErrorCode.SPK_DELETE_ACCEPTANCE;
                            case WORKFLOW -> ArtifactErrorCode.SPK_DELETE_WORKFLOW;
                            case STATE -> ArtifactErrorCode.SPK_DELETE_INELIGIBLE;
                            case null -> ArtifactErrorCode.SPK_STATE_CONFLICT;
                        });
                }
                rememberDeletedPublication(record);
                return true;
            }));
        if (!pending) return;

        deleteArtifactFiles(id);
        transactionTemplate.executeWithoutResult(status -> {
            SpkArtifactDo record = artifactService.getById(id);
            if (record == null) return;
            artifactMapper.unlinkBuilds(id);
            artifactMapper.unlinkRuns(id);
            artifactMapper.unlinkRunNodes(id);
            artifactMapper.deleteDownloads(id);
            artifactMapper.deleteUpstreamImports(id);
            artifactMapper.deleteExternalImports(id);
            artifactMapper.clearExternalReleaseArtifact(id);
            artifactMapper.deleteRuntimeChecks(id);
            artifactMapper.deletePublicationEvents(id);
            artifactService.removeById(id);
            artifactMapper.clearUnusedRetention(record.getPackageId());
            platformEvents.record("PACKAGE", id, "DELETED", null);
        });
    }

    // 与删除标记在同一写事务内更新，避免并发删除较旧版本时降低自动发布的版本要求。
    private void rememberDeletedPublication(SpkArtifactDo record) {
        if (!List.of("WITHDRAWN", "UNLISTED").contains(record.getState()) ||
            !SpkVersion.isNumeric(record.getVersion())) {
            return;
        }
        String previous = artifactMapper.deletedPublicationVersion(record);
        if (previous == null ||
            SpkVersion.compare(record.getVersion(), previous) > 0) {
            artifactMapper.rememberPublicationVersion(record);
        }
    }

    private void deleteArtifactFiles(String id) {
        Path artifactFile = storage.resolve(id + ".spk");
        try {
            Files.deleteIfExists(artifactFile);
            Files.deleteIfExists(artifactFile.resolveSibling(artifactFile.getFileName() + ".dsm-v1.json"));
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_FAILED,
                exception);
        }
    }

    private String archiveRecoveryCutoff() {
        return Instant.now()
            .minus(Objects.requireNonNullElse(automationPolicy.automation().runtime().recoveryDays(),
                    archiveRecoveryDays),
                ChronoUnit.DAYS)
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
        changeState(id, state, actor, null, null, null);
    }

    @Override
    public void publishForTarget(String id,
        PublicationTargetDto target,
        String actor) {
        changeState(id, "PUBLISHED", actor, null, null, target);
    }

    @Override
    public void approveFromWorkflow(String id, String actor, String runId) {
        changeState(id, "APPROVED", actor, runId, null, null);
    }

    @Override
    public void approveFromWorkflow(SpkFileVerification verification,
        String actor,
        String runId) {
        changeState(verification.id(),
            "APPROVED",
            actor,
            runId,
            verification,
            null);
    }

    private void changeState(String id,
        String state,
        String actor,
        String runId,
        SpkFileVerification prepared,
        PublicationTargetDto target) {
        SpkArtifactDto artifact = find(id, false);
        requireTransition(artifact, state, runId);
        if (state.equals(artifact.getState())) {
            if ("APPROVED".equals(state)) {
                SpkFileVerification checked = forRelease(artifact, prepared);
                requireVerification(artifact, checked);
                upgradeRelease.recheck(artifact, storage, checked.upgrade());
            }
            if (runId != null) acceptanceRelease.requireWorkflow(artifact,
                runId);
            return;
        }
        if (target != null) publicationTargets.requireSelection(target,
            target.firmware(),
            null);
        SpkFileVerification verification = List.of("APPROVED",
            "PUBLISHED").contains(state)
            ? forRelease(artifact, prepared)
            : null;
        if (target != null) requireManualTarget(verification, target);
        if ("PUBLISHED".equals(state) &&
            releaseDependencies.prepare(artifact, runId, target) != null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REQUIRED_DEPENDENCY);
        }
        transactionTemplate.executeWithoutResult(status -> {
            SpkArtifactDto current = find(id, false);
            if (verification != null) {
                requireVerification(current, verification);
            }
            if (target != null) publicationTargets.requireSelection(target,
                target.firmware(),
                null);
            if ("PUBLISHED".equals(state)) releaseDependencies.require(current,
                verification,
                runId,
                target);
            transition(current, state, actor, runId, verification);
        });
    }

    /** 已校验文件只在事务外读取，写入前复核制品摘要和设备清单。 */
    private void requireManualTarget(SpkFileVerification verified,
        PublicationTargetDto target) {
        try {
            Map<String, String> info = SpkInspector.inspect(verified.file());
            if (!"noarch".equalsIgnoreCase(info.get("arch")) ||
                !DsmCompatibility.matches(info,
                    target.firmware(),
                    target.machine())) throw new ArtifactException(ArtifactErrorCode.SPK_PUBLICATION_TARGET_INVALID);
        } catch (IOException failure) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                failure);
        }
    }

    @Override
    public boolean publishVerified(String id,
        String firmware,
        String actor,
        BooleanSupplier stillAllowed) {
        return publishVerified(id, firmware, null, actor, stillAllowed);
    }

    @Override
    public boolean publishVerified(String id,
        String firmware,
        PublicationTargetDto target,
        String actor,
        BooleanSupplier stillAllowed) {
        SpkArtifactDto artifact = find(id, false);
        if (!canPublishAutomatically(artifact, firmware, target)) {
            return false;
        }
        if (releaseDependencies.prepare(artifact, null, target) != null) return false;
        SpkFileVerification verification = forRelease(artifact, null);
        return Boolean.TRUE.equals(transactionTemplate.execute(transaction -> {
                SpkArtifactDto current = find(id, false);
                if (!stillAllowed.getAsBoolean() ||
                    !canPublishAutomatically(current, firmware, target)) {
                    return false;
                }
                sourcePolicy.requireOriginal(current);
                requireVerification(current, verification);
                if ("DRAFT".equals(current.getState())) {
                    transition(current, "APPROVED", actor, null, verification);
                    current.setState("APPROVED");
                }
                releaseDependencies.require(current,
                    verification,
                    null,
                    target);
                transition(current, "PUBLISHED", actor, null, verification);
                return true;
            }));
    }

    @Override
    public boolean advancesPublishedVersion(String packageId, String version) {
        return advancesPublishedVersion(packageId, version, null);
    }

    private boolean advancesPublishedVersion(String packageId,
        String version,
        String exceptArtifact) {
        return (SpkVersion.isNumeric(version) &&
            artifactMapper
                .publicationVersions(packageId, exceptArtifact)
                .stream()
                .filter(SpkVersion::isNumeric)
                .allMatch(previous -> SpkVersion.compare(version, previous) > 0));
    }

    private boolean canPublishAutomatically(SpkArtifactDto artifact,
        String firmware,
        PublicationTargetDto target) {
        if (artifact.isPublicReleaseBlocked() ||
            !List.of("DRAFT", "APPROVED").contains(artifact.getState()) ||
            automaticPublicationPaused(artifact.getPackageId()) ||
            !advancesPublishedVersion(artifact.getPackageId(),
                artifact.getVersion(),
                artifact.getId())) {
            return false;
        }
        if (target != null) {
            return (target.firmware().equals(firmware) &&
                publicationTargets.passed(artifact, target));
        }
        return runtimeChecks
            .latestResults(List.of(artifact.getId()), firmware)
            .stream()
            .anyMatch(latest -> "PASSED".equals(latest.result()));
    }

    @Override
    public void publish(SpkFileVerification file, String actor) {
        SpkFileVerification verification = forRelease(find(file.id(), false),
            file);
        transactionTemplate.executeWithoutResult(status -> {
            SpkArtifactDto artifact = find(verification.id(), false);
            requireVerification(artifact, verification);
            releaseDependencies.require(artifact, verification, null);
            transition(artifact, "PUBLISHED", actor, null, verification);
        });
    }

    @Override
    public boolean publishReviewed(SpkFileVerification file,
        String actor,
        String runId) {
        SpkFileVerification verification = forRelease(find(file.id(), false),
            file);
        return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                SpkArtifactDto artifact = find(verification.id(), false);
                if ("PUBLISHED".equals(artifact.getState())) {
                    requireVerification(artifact, verification);
                    sourcePolicy.requireAllowed(artifact, runId);
                    return true;
                }
                if (!"APPROVED".equals(artifact.getState()) ||
                    automaticPublicationPaused(artifact.getPackageId()) ||
                    !canPublishVariant(artifact)) {
                    return false;
                }
                requireVerification(artifact, verification);
                releaseDependencies.require(artifact, verification, runId);
                transition(artifact, "PUBLISHED", actor, runId, verification);
                return true;
            }));
    }

    private boolean canPublishVariant(SpkArtifactDto artifact) {
        if (!SpkVersion.isNumeric(artifact.getVersion())) {
            return false;
        }
        return artifactMapper
            .publicationVariants(artifact.getPackageId(), artifact.getId())
            .stream()
            .filter(previous -> SpkVersion.isNumeric(previous.version()))
            .allMatch(previous -> {
                int order = SpkVersion.compare(artifact.getVersion(),
                    previous.version());
                return (order > 0 ||
                    (order == 0 &&
                        !SpkArchitecture.overlaps(artifact.getArch(),
                            previous.arch())));
            });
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

    @Override
    public SpkFileVerification verifyFile(String id) {
        return verifyArtifactFile(find(id, false));
    }

    @Override
    public SpkFileVerification verifyForRelease(String id) {
        return forRelease(find(id, false), null);
    }

    private SpkFileVerification forRelease(SpkArtifactDto artifact,
        SpkFileVerification prepared) {
        SpkFileVerification file =
            prepared == null ? verifyArtifactFile(artifact) : prepared;
        if (file.upgrade() != null || "PUBLISHED".equals(artifact.getState())) return file;
        SpkUpgradeRelease.Check upgrade = upgradeRelease.require(artifact,
            storage);
        return upgrade == null
            ? file
            : new SpkFileVerification(file.id(),
                  file.file(),
                  file.sha256(),
                  file.attributes(),
                  upgrade);
    }

    @Override
    public SpkFileVerification verifyUnsignedFile(String id) {
        return verifyContents(find(id, false));
    }

    private SpkFileVerification verifyArtifactFile(SpkArtifactDto artifact) {
        SpkFileVerification snapshot = verifyContents(artifact);
        signing.requireValid(artifact);
        return snapshot;
    }

    private SpkFileVerification verifyContents(SpkArtifactDto artifact) {
        if (List.of("ARCHIVED", "PURGING", "PURGED", "DELETING").contains(artifact.getState())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_STATE_CONFLICT);
        }
        Path path = storage.resolve(artifact.getId() + ".spk");
        try {
            BasicFileAttributes before = Files.readAttributes(path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() ||
                before.size() != artifact.getSizeBytes() ||
                !artifact.getSha256().equals(sha256(path))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
            }
            SpkFileVerification verification = new SpkFileVerification(artifact.getId(),
                path,
                artifact.getSha256(),
                before);
            requireSnapshot(artifact, verification);
            return verification;
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }
    }

    private void requireVerification(SpkArtifactDto artifact,
        SpkFileVerification verification) {
        requireSnapshot(artifact, verification);
        signing.requireValid(artifact);
    }

    private void requireSnapshot(SpkArtifactDto artifact,
        SpkFileVerification verification) {
        BasicFileAttributes before = verification.attributes();
        try {
            BasicFileAttributes now = Files.readAttributes(verification.file(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!now.isRegularFile() ||
                !artifact.getId().equals(verification.id()) ||
                !storage
                    .resolve(artifact.getId() + ".spk")
                    .equals(verification.file()) ||
                !artifact.getSha256().equals(verification.sha256()) ||
                artifact.getSizeBytes() != before.size() ||
                now.size() != before.size() ||
                !now.lastModifiedTime().equals(before.lastModifiedTime()) ||
                !Objects.equals(now.fileKey(), before.fileKey())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
            }
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }
    }

    private void requireTransition(SpkArtifactDto artifact,
        String state,
        String runId) {
        if ("APPROVED".equals(state) || "PUBLISHED".equals(state)) {
            sourcePolicy.requireAllowed(artifact, runId);
        }
        if ("PUBLISHED".equals(state) && artifact.isPublicReleaseBlocked()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PRIVATE_PACKAGE);
        }
        if (!state.equals(artifact.getState()) &&
            !canTransition(artifact.getState(), state)) {
            ArtifactErrorCode error =
                "PUBLISHED".equals(state) && "DRAFT".equals(artifact.getState())
                    ? ArtifactErrorCode.SPK_REVIEW_REQUIRED
                    : ArtifactErrorCode.SPK_STATE_CONFLICT;
            throw new ArtifactException(error);
        }
    }

    private void transition(SpkArtifactDto artifact,
        String state,
        String actor,
        String runId,
        SpkFileVerification verification) {
        requireTransition(artifact, state, runId);
        if ("APPROVED".equals(state) || "PUBLISHED".equals(state)) {
            matrix.requireGrant(artifact.getId(),
                runId,
                "PUBLISHED".equals(state));
            acceptanceRelease.requireWorkflow(artifact, runId);
            upgradeRelease.recheck(artifact, storage, verification.upgrade());
        }
        String id = artifact.getId();
        String previous = artifact.getState();
        if (previous.equals(state)) {
            return;
        }
        if ("PUBLISHED".equals(state)) releaseEvidence.require(artifact, runId);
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
        if ("UNLISTED".equals(state) || "WITHDRAWN".equals(state)) {
            releaseChannels.revokeCurrent(id);
            releaseChannels.forgetPrevious(id);
            acceptanceSources.revokeDeviceArtifact(id);
            acceptanceSources.revokeLegacyArtifact(id);
        }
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

    @Override
    public Path catalogFile(String id) {
        SpkArtifactDto item = find(id, true);
        return storage.resolve(item.getId() + ".spk");
    }

    /**
     * 获取允许公开下载的文件路径。
     */
    @Override
    public Path file(String id) {
        SpkArtifactDto item = find(id, true);
        if (!signing.enabled()) return storage.resolve(id + ".spk");
        try {
            return verifyContents(item).file();
        } catch (ArtifactException unavailable) {
            // 公开目录跳过损坏的单个包，管理员仍可核实具体原因。
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND,
                unavailable);
        }
    }

    @Override
    public Path verificationFile(String id) {
        return verifyFile(id).file();
    }

    @Override
    public SpkCompatibilityDto compatibility(String id) {
        SpkArtifactDo artifact = artifactService.getById(id);
        if (artifact == null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
        return SpkCompatibilityDto.from(artifact);
    }

    @Override
    public SpkDsmPresentationDto dsmPresentation(String id) {
        SpkArtifactDto artifact = find(id, false);
        SpkFileVerification verification = verifyArtifactFile(artifact);
        try {
            SpkInspector.PackageInfo info = SpkInspector.inspectPackageInfo(verification.file());
            SpkInspector.DsmConfiguration configuration =
                SpkInspector.inspectDsmConfiguration(verification.file());
            boolean containerDependency =
                SpkInspector.hasContainerInfoDependency(new String(info.content(), StandardCharsets.UTF_8));
            requireVerification(artifact, verification);
            return SpkDsmPresentationDto.from(info.fields(),
                configuration.dependencies(),
                containerDependency || configuration.requiresContainer());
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

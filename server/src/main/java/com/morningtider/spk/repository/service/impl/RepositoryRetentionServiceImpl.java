package com.morningtider.spk.repository.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.entity.SpkPublicationEventDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkPublicationEventMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.repository.dto.RetentionPolicyDto;
import com.morningtider.spk.repository.dto.RetentionRunDto;
import com.morningtider.spk.repository.entity.RetentionArtifactDo;
import com.morningtider.spk.repository.entity.RetentionPolicyDo;
import com.morningtider.spk.repository.exception.RepositoryErrorCode;
import com.morningtider.spk.repository.exception.RepositoryException;
import com.morningtider.spk.repository.mapper.RepositoryRetentionMapper;
import com.morningtider.spk.repository.service.RepositoryRetentionService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 按实际 SPK 兼容目标和 DSM 数字版本保留公开历史。
 * 核验文件在写事务外进行，领取时复查保留版本、引用和策略修订。
 */
@Service
@Slf4j
public class RepositoryRetentionServiceImpl
    implements RepositoryRetentionService
{

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ACTOR = "system:repository-retention";
    private static final int PREVIEW_LIMIT = 100;
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    @Resource
    private RepositoryRetentionMapper retention;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkPublicationEventMapper publications;

    @Resource
    private PlatformWebhookService webhook;

    @Resource
    private TransactionTemplate transactions;

    @Value("${platform.storage}")
    private String storage;

    @Override
    @Transactional(readOnly = true)
    public Status status(String packageId) {
        requirePackage(packageId);
        RetentionPolicyDo policy = retention.selectById(packageId);
        if (policy == null) {
            return new Status(packageId,
                new RetentionPolicyDto(false, 2, 0, "03:00"),
                ZONE.getId(),
                null,
                0,
                0);
        }
        return new Status(packageId,
            toDto(policy),
            ZONE.getId(),
            policy.getLastRunAt(),
            policy.getLastDeleted(),
            policy.getLastFailed());
    }

    private void requirePackage(String packageId) {
        if (!retention.hasPackage(packageId)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_NOT_FOUND);
        }
    }

    private RetentionPolicyDto toDto(RetentionPolicyDo policy) {
        return new RetentionPolicyDto(policy.isEnabled(),
            policy.getKeepHistory(),
            policy.getMinimumAgeDays(),
            policy.getDailyTime());
    }

    @Override
    @Transactional
    public Status save(String packageId,
        RetentionPolicyDto policy,
        String actor) {
        requirePackage(packageId);
        RetentionPolicyDo row = new RetentionPolicyDo();
        row.setPackageId(packageId);
        row.setEnabled(policy.enabled());
        row.setKeepHistory(policy.keepHistory());
        row.setMinimumAgeDays(policy.minimumAgeDays());
        row.setDailyTime(policy.dailyTime());
        row.setUpdatedBy(actor);
        if (policy.enabled()) {
            row.setNextRunAt(nextRun(Instant.now(), policy.dailyTime()));
        }
        retention.savePolicy(row);
        return status(packageId);
    }

    private long nextRun(Instant now, String dailyTime) {
        ZonedDateTime next = now.atZone(ZONE).with(LocalTime.parse(dailyTime));
        if (!next.toInstant().isAfter(now)) {
            next = next.plusDays(1);
        }
        return next.toInstant().toEpochMilli();
    }

    @Override
    public Preview preview(String packageId, RetentionPolicyDto policy) {
        requirePackage(packageId);
        List<Candidate> candidates = candidates(packageId,
            policy,
            Instant.now());
        long bytes = candidates
            .stream()
            .mapToLong(c -> c.artifact().sizeBytes())
            .sum();
        List<Item> items = candidates
            .stream()
            .limit(PREVIEW_LIMIT)
            .map(Candidate::artifact)
            .map(a ->
                new Item(a.id(),
                    a.packageId(),
                    a.displayName(),
                    a.version(),
                    a.arch(),
                    a.sizeBytes(),
                    a.publishedAt()))
            .toList();
        return new Preview(packageId, candidates.size(), bytes, items);
    }

    @Override
    public Status runNow(String packageId,
        RetentionRunDto request,
        String actor) {
        requirePackage(packageId);
        if (!running.add(packageId)) {
            throw new RepositoryException(RepositoryErrorCode.RETENTION_RUNNING);
        }
        try {
            RetentionPolicyDo row = retention.selectById(packageId);
            if (row == null || !row.isEnabled()) {
                throw new RepositoryException(RepositoryErrorCode.RETENTION_POLICY_REQUIRED);
            }
            if (!toDto(row).equals(request.policy())) {
                throw new RepositoryException(RepositoryErrorCode.RETENTION_PREVIEW_STALE);
            }
            Instant now = Instant.now();
            List<RetentionArtifactDo> snapshot = retention.published(packageId,
                row.getKeepHistory() + 1,
                now.toEpochMilli());
            List<Candidate> plan = candidates(snapshot, request.policy(), now);
            Set<String> confirmed = new HashSet<>(request.artifactIds());
            if (plan.isEmpty() ||
                plan.size() > PREVIEW_LIMIT ||
                plan.size() != request.artifactIds().size() ||
                plan
                    .stream()
                    .anyMatch(candidate ->
                            !confirmed.contains(candidate.artifact().id()))) {
                throw new RepositoryException(RepositoryErrorCode.RETENTION_PREVIEW_STALE);
            }
            Set<String> verified = new HashSet<>();
            for (Candidate candidate : plan) {
                verifyCandidate(candidate, verified);
            }
            // 所有文件核验完再开启写事务。任一版本失去资格，则整批撤销领取，不删除文件。
            transactions.executeWithoutResult(status -> {
                if (retention.claimManualRun(row) != 1 ||
                    !retention
                        .published(packageId,
                            row.getKeepHistory() + 1,
                            now.toEpochMilli())
                        .equals(snapshot)) {
                    throw new RepositoryException(RepositoryErrorCode.RETENTION_PREVIEW_STALE);
                }
                row.setRevision(row.getRevision() + 1);
                for (Candidate candidate : plan) {
                    if (!claim(candidate, row, now, actor)) {
                        throw new RepositoryException(RepositoryErrorCode.RETENTION_PREVIEW_STALE);
                    }
                }
            });
            int deleted = 0;
            for (Candidate candidate : plan) {
                if (purgeClaimed(candidate, row, now, actor)) {
                    deleted++;
                }
            }
            finishRun(row, now, deleted, plan.size() - deleted);
            return status(packageId);
        } finally {
            running.remove(packageId);
        }
    }

    @Override
    public void runDue(Instant now) {
        for (RetentionPolicyDo row : retention.due(now.toEpochMilli())) {
            if (!running.add(row.getPackageId())) {
                continue;
            }
            try {
                runPackage(row, now);
            } catch (RuntimeException error) {
                log.error("套件 {} 的清理调度失败，异常类型 {}",
                    row.getPackageId(),
                    error.getClass().getSimpleName());
            } finally {
                running.remove(row.getPackageId());
            }
        }
    }

    private void runPackage(RetentionPolicyDo row, Instant now) {
        long next = nextRun(now, row.getDailyTime());
        if (retention.claimRun(row, next) != 1) {
            return;
        }
        row.setNextRunAt(next);
        int deleted = 0;
        int failed = 0;
        try {
            for (String id : retention.pending(row, null, now.toEpochMilli())) {
                if (retry(id, row, now)) {
                    deleted++;
                } else {
                    failed++;
                }
            }
            Set<String> verified = new HashSet<>();
            for (Candidate candidate : candidates(row.getPackageId(),
                toDto(row),
                now)) {
                try {
                    verifyCandidate(candidate, verified);
                    if (Boolean.TRUE.equals(transactions.execute(status ->
                                claim(candidate, row, now, ACTOR)))) {
                        if (purgeClaimed(candidate, row, now, ACTOR)) {
                            deleted++;
                        } else {
                            failed++;
                        }
                    }
                } catch (RuntimeException error) {
                    failed++;
                    log.warn("安装包 {} 清理失败，异常类型 {}",
                        candidate.artifact().id(),
                        error.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException error) {
            failed++;
            log.error("无法完成套件 {} 的公开版本清理，异常类型 {}",
                row.getPackageId(),
                error.getClass().getSimpleName());
        }
        finishRun(row, now, deleted, failed);
    }

    private boolean purgeClaimed(Candidate candidate,
        RetentionPolicyDo row,
        Instant now,
        String actor) {
        String id = candidate.artifact().id();
        try {
            packages.purge(id,
                actor,
                artifact ->
                    !retention.pending(row, id, now.toEpochMilli()).isEmpty() &&
                    unchanged(candidate.release()));
            return true;
        } catch (RuntimeException error) {
            log.warn("安装包 {} 清理失败，异常类型 {}",
                id,
                error.getClass().getSimpleName());
            return false;
        }
    }

    private void finishRun(RetentionPolicyDo row,
        Instant now,
        int deleted,
        int failed) {
        retention.finishRun(row, now.toString(), deleted, failed);
        log.info("套件 {} 公开版本清理完成，成功 {} 个，失败 {} 个",
            row.getPackageId(),
            deleted,
            failed);
    }

    private void verifyCandidate(Candidate candidate, Set<String> verified) {
        verify(candidate.release(), verified);
        for (Release retained : candidate.newer()) {
            verify(retained, verified);
        }
    }

    /**
     * 预览只读取归档元数据。实际清理前完整核验参与决策的文件，每份只计算一次摘要。
     */
    private void verify(Release release, Set<String> verified) {
        String id = release.artifact().id();
        if (!verified.contains(id)) {
            packages.verifyFile(id);
            verified.add(id);
        }
    }

    @Override
    public void purge(String id, String actor) {
        packages.purge(id, actor, artifact ->
            mayRetry(artifact,
                retention.selectById(artifact.getPackageId()),
                Instant.now()));
    }

    private boolean retry(String id, RetentionPolicyDo policy, Instant now) {
        try {
            packages.purge(id, ACTOR, artifact ->
                mayRetry(artifact, policy, now));
            return true;
        } catch (RuntimeException error) {
            log.warn("安装包 {} 重试清理失败，异常类型 {}",
                id,
                error.getClass().getSimpleName());
            return false;
        }
    }

    private boolean mayRetry(SpkArtifactDto artifact,
        RetentionPolicyDo policy,
        Instant now) {
        String id = artifact.getId();
        if (policy == null ||
            !policy.isEnabled() ||
            !policy.getPackageId().equals(artifact.getPackageId()) ||
            !id.matches("[a-zA-Z0-9_-]{1,36}")) {
            return false;
        }
        Path file = Path.of(storage).resolve(id + ".spk");
        try {
            return (exclusiveFiles(file) &&
                matchesPendingFile(artifact, file) &&
                !retention.pending(policy, id, now.toEpochMilli()).isEmpty());
        } catch (IOException error) {
            throw new ArtifactException(ArtifactErrorCode.SPK_PURGE_FAILED,
                error);
        }
    }

    /**
     * 清理失败时原包可能已删除。尚存的文件须与入库记录一致，避免误删替换文件。
     */
    private boolean matchesPendingFile(SpkArtifactDto artifact,
        Path file) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        BasicFileAttributes before = Files.readAttributes(file,
            BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() != artifact.getSizeBytes()) {
            return false;
        }
        try (InputStream input = Files.newInputStream(file,
                LinkOption.NOFOLLOW_LINKS)) {
            return (artifact.getSha256().equals(DigestUtils.sha256Hex(input)) &&
                unchanged(file, before));
        }
    }

    private List<Candidate> candidates(String packageId,
        RetentionPolicyDto policy,
        Instant now) {
        return candidates(retention.published(packageId,
                policy.keepHistory() + 1,
                now.toEpochMilli()),
            policy,
            now);
    }

    private List<Candidate> candidates(List<RetentionArtifactDo> published,
        RetentionPolicyDto policy,
        Instant now) {
        int retained = policy.keepHistory() + 1;
        Instant cutoff = now.minus(policy.minimumAgeDays(), ChronoUnit.DAYS);
        Map<Target, Map<String, List<Release>>> groups = new LinkedHashMap<>();
        for (RetentionArtifactDo row : published) {
            if (row.publishedAt() == null ||
                !SpkVersion.isNumeric(row.version()) ||
                !row.id().matches("[a-zA-Z0-9_-]{1,36}")) {
                continue;
            }
            try {
                Path file = packages.file(row.id());
                if (!exclusiveFiles(file)) {
                    continue;
                }
                BasicFileAttributes attributes = Files.readAttributes(file,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isRegularFile() ||
                    attributes.size() != row.sizeBytes()) {
                    continue;
                }
                Map<String, String> info = SpkInspector.inspect(file);
                if (!row.packageId().equals(info.get("package")) ||
                    !row.version().equals(info.get("version")) ||
                    !row.arch().equals(info.get("arch"))) {
                    continue;
                }
                groups
                    .computeIfAbsent(Target.from(info), key ->
                        new TreeMap<>(SpkVersion::newestFirst))
                    .computeIfAbsent(row.version(), key -> new ArrayList<>())
                    .add(new Release(row, file, attributes));
            } catch (IOException | ArtifactException error) {
                log.warn("跳过无法核验的公开安装包 {}", row.id());
            }
        }

        List<Candidate> result = new ArrayList<>();
        for (Map<String, List<Release>> versions : groups.values()) {
            // 比较相等的数字版本共用保留名额，领取时每个名额都必须仍有一个更高版本。
            List<Release> newer = new ArrayList<>();
            for (List<Release> releases : versions.values()) {
                if (newer.size() < retained) {
                    newer.add(releases.getFirst());
                    continue;
                }
                for (Release release : releases) {
                    RetentionArtifactDo row = release.artifact();
                    if (!row.referenced() &&
                        !Instant.parse(row.publishedAt()).isAfter(cutoff)) {
                        result.add(new Candidate(release, newer));
                    }
                }
            }
        }
        return result;
    }

    private boolean claim(Candidate candidate,
        RetentionPolicyDo policy,
        Instant now,
        String actor) {
        RetentionArtifactDo artifact = candidate.artifact();
        if (packages.find(artifact.id(), false).isPublicReleaseBlocked() ||
            !unchanged(candidate.release()) ||
            !candidate.newer().stream().allMatch(this::unchanged)) {
            return false;
        }
        List<String> ids = candidate
            .newer()
            .stream()
            .map(release -> release.artifact().id())
            .toList();
        if (retention.claimPurge(artifact, ids, policy, now.toEpochMilli()) != 1) {
            return false;
        }

        SpkPublicationEventDo event = new SpkPublicationEventDo();
        event.setId(UUID.randomUUID().toString());
        event.setArtifactId(artifact.id());
        event.setPreviousState("PUBLISHED");
        event.setNewState("PURGING");
        event.setActor(actor);
        Instant claimed = Instant.now();
        event.setOccurredAt(claimed.toString());
        publications.insert(event);
        webhook.enqueue(new PlatformWebhookEventDto(event.getId(),
                "PACKAGE",
                artifact.id(),
                "PURGING",
                null,
                claimed.toEpochMilli()));
        return true;
    }

    private boolean unchanged(Release release) {
        return unchanged(release.file(), release.attributes());
    }

    private boolean unchanged(Path file, BasicFileAttributes before) {
        try {
            BasicFileAttributes after = Files.readAttributes(file,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            return (after.size() == before.size() &&
                after.lastModifiedTime().equals(before.lastModifiedTime()) &&
                Objects.equals(after.fileKey(), before.fileKey()) &&
                exclusiveFiles(file));
        } catch (IOException error) {
            return false;
        }
    }

    private boolean exclusiveFiles(Path file) throws IOException {
        return (exclusive(file) &&
            exclusive(file.resolveSibling(file.getFileName() + ".dsm-v1.json")));
    }

    private boolean exclusive(Path file) throws IOException {
        return (Files.notExists(file, LinkOption.NOFOLLOW_LINKS) ||
            (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) &&
                file
                    .getFileSystem()
                    .supportedFileAttributeViews()
                    .contains("unix") &&
                Integer.valueOf(1).equals(Files.getAttribute(file,
                        "unix:nlink",
                        LinkOption.NOFOLLOW_LINKS))));
    }

    private record Release(RetentionArtifactDo artifact,
        Path file,
        BasicFileAttributes attributes) {}

    private record Candidate(Release release, List<Release> newer) {
        private RetentionArtifactDo artifact() {
            return release.artifact();
        }
    }

    /**
     * 直接读 INFO，兼容尚未回填兼容字段的老库，避免预览时创建 DSM 索引。
     */
    private record Target(String packageId,
        List<String> arch,
        String minimum,
        String maximum,
        List<String> models,
        List<String> excludedModels,
        List<String> excludedArch,
        boolean beta) {
        private static Target from(Map<String, String> info) {
            return new Target(info.get("package"),
                tokens(info, "arch"),
                info.getOrDefault("os_min_ver", "").strip(),
                info.getOrDefault("os_max_ver", "").strip(),
                tokens(info, "model"),
                tokens(info, "exclude_model"),
                tokens(info, "exclude_arch"),
                List.of("true", "yes", "1").contains(info
                        .getOrDefault("beta", "")
                        .strip()
                        .toLowerCase(Locale.ROOT)));
        }

        private static List<String> tokens(Map<String, String> info,
            String key) {
            return Arrays.stream(info
                    .getOrDefault(key, "")
                    .toLowerCase(Locale.ROOT)
                    .strip()
                    .split("\\s+"))
                .distinct()
                .sorted()
                .toList();
        }
    }
}

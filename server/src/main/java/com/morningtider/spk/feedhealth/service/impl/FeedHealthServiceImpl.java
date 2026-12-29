package com.morningtider.spk.feedhealth.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto.Download;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto.Issue;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto.Report;
import com.morningtider.spk.feedhealth.entity.FeedHealthDo;
import com.morningtider.spk.feedhealth.exception.FeedHealthErrorCode;
import com.morningtider.spk.feedhealth.exception.FeedHealthException;
import com.morningtider.spk.feedhealth.mapper.FeedHealthMapper;
import com.morningtider.spk.feedhealth.service.FeedHealthService;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.component.ExternalLinkProbe;
import com.morningtider.spk.source.component.LiveDirectoryReader;
import com.morningtider.spk.source.component.LiveDirectoryReader.Read;
import com.morningtider.spk.source.component.PublicFeedParser;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import jakarta.annotation.Resource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 按已授权聚合规则巡检候选目录。默认抽样，可显式开启分批完整下载。
 */
@Slf4j
@Service
public class FeedHealthServiceImpl implements FeedHealthService {

    private static final int EXAMPLES = 12;
    private static final long RECENT = Duration.ofHours(24).toMillis();

    @Resource
    private FeedHealthMapper records;

    @Resource
    private ExternalSourceConfigMapper sources;

    @Resource
    private LiveDirectoryReader reader;

    @Resource
    private ExternalLinkProbe probe;

    @Resource
    private PackageStore packages;

    @Resource
    private PlatformEventService events;

    @Resource
    private ObjectMapper json;

    @Resource
    private TransactionTemplate transactions;

    private final Semaphore slots = new Semaphore(2);

    private record History(Report report,
        List<String> catalog,
        List<Issue> failures,
        String cursor,
        Set<String> covered) {}

    @Override
    public FeedHealthDto get(String id) {
        return view(current(required(id)));
    }

    private Feed required(String id) {
        Feed feed = sources.feed(id);
        if (feed == null ||
            !feed.enabled() ||
            feed.revision() == null ||
            sources.findToken(id, feed.url()) != null ||
            PublicFeedParser.privateLink(URI.create(feed.url()))) {
            throw new FeedHealthException(FeedHealthErrorCode.DISABLED);
        }
        return feed;
    }

    private FeedHealthDo current(Feed feed) {
        FeedHealthDo row = records.current(feed.id());
        if (row == null) {
            row = new FeedHealthDo();
            row.setSourceId(feed.id());
            row.setFeedRevision(feed.revision());
            row.setRevision(feed.revision());
            String model = sources.model(feed.id());
            row.setModel(model == null ? DsmTarget.DEFAULT.unique() : model);
        }
        if (!feed.revision().equals(row.getFeedRevision())) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        return row;
    }

    private History history(FeedHealthDo row) {
        if (row.getReportJson() == null) return new History(null,
            List.of(),
            List.of(),
            null,
            Set.of());
        try {
            return json.readValue(row.getReportJson(), History.class);
        } catch (JsonProcessingException error) {
            throw new FeedHealthException(FeedHealthErrorCode.STORAGE, error);
        }
    }

    private FeedHealthDto view(FeedHealthDo row) {
        return new FeedHealthDto(row.getRevision(),
            row.getModel(),
            row.getIntervalMinutes(),
            row.getBudgetMiB(),
            row.getClaimUntil() != null &&
                row.getClaimUntil() > System.currentTimeMillis(),
            history(row).report());
    }

    @Override
    public FeedHealthDto save(String id,
        String revision,
        String model,
        int intervalMinutes) {
        return save(id, revision, model, intervalMinutes, null);
    }

    @Override
    public FeedHealthDto save(String id,
        String revision,
        String model,
        int intervalMinutes,
        Integer budgetMiB) {
        if (budgetMiB != null && (budgetMiB < 0 || budgetMiB > 16384)) throw new FeedHealthException(FeedHealthErrorCode.BUDGET);
        DsmTarget target = DsmTarget.fromUnique(model);
        if (target == null ||
            (intervalMinutes != 0 &&
                (intervalMinutes < 15 || intervalMinutes > 10080))) {
            throw new FeedHealthException(FeedHealthErrorCode.INVALID);
        }
        FeedHealthDo row = current(required(id));
        if (!row.getRevision().equals(revision)) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        row.setModel(target.unique());
        row.setRevision(UUID.randomUUID().toString());
        row.setIntervalMinutes(intervalMinutes);
        int previousBudget = row.getBudgetMiB();
        if (budgetMiB != null) row.setBudgetMiB(budgetMiB);
        transactions.executeWithoutResult(status -> {
            if (records.configure(row, revision, System.currentTimeMillis()) !=
                1) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
            records.saveBudget(row);
            if (row.getBudgetMiB() != previousBudget) {
                events.record("EXTERNAL",
                    id,
                    row.getBudgetMiB() > 0
                        ? "FULL_CHECK_CONFIGURED"
                        : "FULL_CHECK_DISABLED",
                    null);
            }
        });
        FeedHealthDto saved = get(id);
        if (!row.getRevision().equals(saved.revision())) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        return saved;
    }

    @Override
    public FeedHealthDto check(String id, String revision) {
        Feed feed = required(id);
        FeedHealthDo row = current(feed);
        if (!row.getRevision().equals(revision)) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        if (revision.equals(feed.revision())) {
            FeedHealthDto saved = save(id, revision, row.getModel(), 0);
            row = current(feed);
            if (!row.getRevision().equals(saved.revision())) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        }
        return inspect(feed, row, true);
    }

    @Override
    public void runDue() {
        for (String id : records.due(System.currentTimeMillis())) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                Feed feed = required(id);
                inspect(feed, current(feed), false);
            } catch (ServiceException error) {
                log.warn("第三方源巡检未提交，来源 {}，错误码 {}",
                    id,
                    error.getErrorCode());
            } catch (RuntimeException error) {
                log.warn("第三方源巡检异常，来源 {}", id);
            }
        }
    }

    private FeedHealthDto inspect(Feed feed, FeedHealthDo row, boolean manual) {
        if (!slots.tryAcquire()) throw new FeedHealthException(FeedHealthErrorCode.BUSY);
        try {
            String token = UUID.randomUUID().toString();
            if (records.claim(row, token, System.currentTimeMillis(), manual) !=
                1) {
                throw new FeedHealthException(FeedHealthErrorCode.BUSY);
            }
            row.setClaim(token);
            History previous = history(row);
            History next = measure(feed, row, previous, manual);
            row.setCheckedAt(next.report().checkedAt());
            row.setClaimUntil(null);
            try {
                row.setReportJson(json.writeValueAsString(next));
            } catch (JsonProcessingException error) {
                throw new FeedHealthException(FeedHealthErrorCode.STORAGE,
                    error);
            }
            transactions.executeWithoutResult(status -> {
                if (records.finish(row, token) != 1) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
                boolean priorAlert =
                    previous.report() != null && previous.report().alert();
                if (priorAlert != next.report().alert()) {
                    events.record("EXTERNAL",
                        feed.id(),
                        priorAlert ? "ALERT_RESOLVED" : "ALERT_OPEN",
                        null);
                }
            });
            return view(row);
        } finally {
            slots.release();
        }
    }

    private History measure(Feed feed,
        FeedHealthDo row,
        History previous,
        boolean manual) {
        long start = System.nanoTime();
        Read read = reader
            .read(List.of(feed), DsmTarget.fromUnique(row.getModel()), "chs")
            .get(feed.id());
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        boolean live = "LIVE".equals(read.outcome());
        if (!feed.equals(required(feed.id()))) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        Candidates candidates = candidates(feed, row.getModel(), read);
        TreeMap<String, Issue> failures = new TreeMap<>();
        for (Issue issue : previous.failures()) {
            DsmExternalPackageVo current = candidates.items.get(key(issue.packageId()));
            if (!live ||
                (current != null && current.version().equals(issue.version()))) {
                failures.put(key(issue.packageId()), issue);
            }
        }
        String cursor = previous.cursor();
        String sampledId = null;
        String sample = "SKIPPED";
        Download download = null;
        Set<String> covered = new TreeSet<>();
        if (row.getBudgetMiB() > 0) {
            if (previous.covered() != null) covered.addAll(previous.covered());
            if (live) download = download(feed,
                row,
                start,
                candidates,
                failures,
                covered);
        } else if (live && !candidates.items.isEmpty()) {
            String selected =
                cursor == null ? null : candidates.items.higherKey(cursor);
            if (selected == null) selected = candidates.items.firstKey();
            if (manual && !failures.isEmpty()) selected = failures.firstKey();
            DsmExternalPackageVo item = candidates.items.get(selected);
            sampledId = item.packageId();
            cursor = selected;
            requireLease(feed, row);
            sample = probe.inspect(item);
            if ("VERIFIED".equals(sample)) {
                failures.remove(selected);
            } else if (!Set.of("HEAD_ONLY", "HEAD_SIZE").contains(sample)) {
                failures.put(selected,
                    new Issue(sampledId, item.version(), sample));
            }
        }
        boolean partial =
            download != null && !"COMPLETE".equals(download.stop());
        boolean alert =
            (partial &&
                previous.report() != null &&
                previous.report().alert()) ||
            !live ||
            read.directory().items().isEmpty() ||
            read.directory().invalidDigests() > 0 ||
            read.directory().invalidLinks() > 0 ||
            !candidates.duplicates.isEmpty() ||
            !failures.isEmpty();
        Long lastSuccess =
            previous.report() == null
                ? null
                : previous.report().lastSuccessAt();
        long now = System.currentTimeMillis();
        if (!alert && !partial) lastSuccess = now;
        Report report = new Report(now,
            lastSuccess,
            read.fetchedAt(),
            elapsed,
            read.outcome(),
            read.directory().total(),
            read.directory().items().size(),
            candidates.items.size(),
            read.directory().invalidDigests(),
            read.directory().invalidLinks(),
            candidates.duplicates.size(),
            candidates.duplicates.stream().limit(EXAMPLES).toList(),
            sampledId,
            sample,
            failures.size(),
            failures.values().stream().limit(EXAMPLES).toList(),
            alert,
            download);
        return new History(report,
            List.copyOf(candidates.items.keySet()),
            List.copyOf(failures.values()),
            cursor,
            covered);
    }

    private void requireLease(Feed feed, FeedHealthDo row) {
        FeedHealthDo latest = records.current(feed.id());
        if (latest == null ||
            !row.getClaim().equals(latest.getClaim()) ||
            latest.getClaimUntil() == null ||
            latest.getClaimUntil() <= System.currentTimeMillis() ||
            !feed.equals(required(feed.id()))) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
    }

    private Download download(Feed feed,
        FeedHealthDo row,
        long start,
        Candidates candidates,
        TreeMap<String, Issue> failures,
        Set<String> covered) {
        long budget = row.getBudgetMiB() * 1024L * 1024;
        long bytes = 0;
        int attempted = 0;
        int verified = 0;
        String stop = "COMPLETE";
        TreeMap<String, String> signatures = new TreeMap<>();
        candidates.items.forEach((id, item) ->
            signatures.put(id, signature(item)));
        covered.retainAll(new TreeSet<>(signatures.values()));
        for (String id : candidates.items.keySet()) {
            String signature = signatures.get(id);
            if (covered.contains(signature)) continue;
            long remaining =
                Duration.ofSeconds(60).toNanos() - (System.nanoTime() - start);
            if (remaining < Duration.ofSeconds(3).toNanos() ||
                Thread.currentThread().isInterrupted()) {
                stop = "TIME";
                break;
            }
            if (attempted >= 128) {
                stop = "COUNT";
                break;
            }
            DsmExternalPackageVo item = candidates.items.get(id);
            long size = item.original().path("size").asLong();
            if (size <= budget && size > budget - bytes) {
                stop = "BUDGET";
                break;
            }
            String reason = "OVERSIZE";
            if (size <= budget) {
                requireLease(feed, row);
                ExternalLinkProbe.Result result = probe.verify(item,
                    budget - bytes,
                    remaining);
                bytes += result.bytes();
                reason = result.reason();
                if ("DEFERRED".equals(reason) ||
                    ("NEEDS_MARGIN".equals(reason) && size < budget)) {
                    stop = "BUDGET";
                    break;
                }
                if ("TIMEOUT".equals(reason) &&
                    remaining < Duration.ofSeconds(45).toNanos() &&
                    System.nanoTime() - start >=
                        Duration.ofSeconds(60).toNanos()) {
                    stop = "TIME";
                    break;
                }
            }
            attempted++;
            covered.add(signature);
            if ("VERIFIED".equals(reason)) {
                verified++;
                failures.remove(id);
            } else {
                failures.put(id,
                    new Issue(item.packageId(), item.version(), reason));
                if ("LIMITED".equals(reason) &&
                    covered.size() < signatures.size()) {
                    stop = "LIMITED";
                    break;
                }
            }
        }
        int processed = covered.size();
        if ("COMPLETE".equals(stop)) covered.clear();
        return new Download(attempted, verified, bytes, processed, stop);
    }

    // 只持久化指纹。版本、摘要、大小或直连 URL 变化后，同一 ID 会在当前周期重新校验。
    private String signature(DsmExternalPackageVo item) {
        String text = String.join("\n",
            item.packageId(),
            item.version(),
            item.original().path("size").asText(),
            item.original().path("md5").asText(),
            item.original().path("checksum").asText(),
            item.original().path("link").asText());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new FeedHealthException(FeedHealthErrorCode.STORAGE, error);
        }
    }

    private record Candidates(TreeMap<String, DsmExternalPackageVo> items,
        Set<String> duplicates) {}

    private Candidates candidates(Feed feed, String model, Read read) {
        Set<String> allow = ids(feed.allowIds().lines());
        Set<String> deny = ids(feed.denyIds().lines());
        Set<String> reserved = ids(packages.reservedPackageIds().stream());
        Set<String> duplicates = new TreeSet<>();
        TreeMap<String, DsmExternalPackageVo> items = new TreeMap<>();
        for (DsmExternalPackageVo item : read.directory().items()) {
            String id = key(item.packageId());
            if (deny.contains(id) || (!allow.isEmpty() && !allow.contains(id))) continue;
            if (reserved.contains(id)) continue;
            if (items.containsKey(id)) duplicates.add(id);
            items.merge(id, item, (left, right) ->
                SpkVersion.compare(left.version(), right.version()) < 0
                    ? right
                    : left);
        }
        if (!items.isEmpty()) {
            try {
                duplicates.addAll(records.others(feed.id(),
                        model,
                        feed.firmware(),
                        System.currentTimeMillis() - RECENT,
                        json.writeValueAsString(items.keySet())));
            } catch (JsonProcessingException error) {
                throw new FeedHealthException(FeedHealthErrorCode.STORAGE,
                    error);
            }
        }
        return new Candidates(items, duplicates);
    }

    private Set<String> ids(Stream<String> input) {
        return input.map(this::key).collect(Collectors.toSet());
    }

    private String key(String id) {
        return id.toLowerCase(Locale.ROOT);
    }
}

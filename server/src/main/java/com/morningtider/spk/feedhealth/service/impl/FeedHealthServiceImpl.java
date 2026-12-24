package com.morningtider.spk.feedhealth.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto;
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
import java.time.Duration;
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
 * 按已授权聚合规则巡检本次目标的候选目录。每轮仅抽查一个链接，保留未复核的下载异常。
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
        String cursor) {}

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
            row.setModel(DsmTarget.DEFAULT.unique());
        }
        if (!feed.revision().equals(row.getFeedRevision())) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
        return row;
    }

    private History history(FeedHealthDo row) {
        if (row.getReportJson() == null) return new History(null,
            List.of(),
            List.of(),
            null);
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
            row.getClaimUntil() != null &&
                row.getClaimUntil() > System.currentTimeMillis(),
            history(row).report());
    }

    @Override
    public FeedHealthDto save(String id,
        String revision,
        String model,
        int intervalMinutes) {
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
        if (records.configure(row, revision, System.currentTimeMillis()) != 1) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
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
        if (live && !candidates.items.isEmpty()) {
            String selected =
                cursor == null ? null : candidates.items.higherKey(cursor);
            if (selected == null) selected = candidates.items.firstKey();
            if (manual && !failures.isEmpty()) selected = failures.firstKey();
            DsmExternalPackageVo item = candidates.items.get(selected);
            sampledId = item.packageId();
            cursor = selected;
            FeedHealthDo latest = records.current(feed.id());
            if (latest == null || !row.getClaim().equals(latest.getClaim())) throw new FeedHealthException(FeedHealthErrorCode.CHANGED);
            sample = probe.inspect(item);
            if (Set.of("VERIFIED", "HEAD_ONLY", "HEAD_SIZE").contains(sample)) {
                failures.remove(selected);
            } else {
                failures.put(selected,
                    new Issue(sampledId, item.version(), sample));
            }
        }
        boolean alert =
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
        if (!alert) lastSuccess = now;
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
            alert);
        return new History(report,
            List.copyOf(candidates.items.keySet()),
            List.copyOf(failures.values()),
            cursor);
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

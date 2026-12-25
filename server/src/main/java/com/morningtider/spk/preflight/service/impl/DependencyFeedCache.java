package com.morningtider.spk.preflight.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.dto.ExternalFeedResultDto.Selection;
import com.morningtider.spk.source.dto.ExternalFeedResultDto.Status;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import com.morningtider.spk.source.service.ExternalFeedService;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 仅缓存正式聚合已准入的公开版本与依赖声明，不保留外部下载地址。
 * 当前修订、设备和 DSM 必须相同，过期、故障备用和已保留的套件均不作为放行证据。
 */
@Component
class DependencyFeedCache {

    private static final long TTL = Duration.ofMinutes(5).toMillis();
    private static final int TARGETS = 16;
    private static final Map<String, String> FIELDS = Map.of("deppkgs",
        "install_dep_packages",
        "conflictpkgs",
        "install_conflict_packages",
        "depsers",
        "start_dep_services",
        "install_dep_services",
        "install_dep_services",
        "install_break_packages",
        "install_break_packages",
        "install_replace_packages",
        "install_replace_packages",
        "sspks_recommend_packages",
        "sspks_recommend_packages");

    @Resource
    private ExternalSourceConfigMapper config;

    @Resource
    @Lazy
    private ExternalFeedService feeds;

    @Resource
    @Lazy
    private PackageStore packages;

    record Entry(String source,
        String version,
        Map<String, String> declarations) {}

    record Directory(boolean checked,
        Map<String, Entry> items,
        String warning) {
        static final Directory NONE = new Directory(false, Map.of(), null);
    }

    private record Key(String firmware,
        DsmTarget target,
        List<String> revisions) {}

    private record Snapshot(long checked, Directory directory) {}

    private final Map<Key, Snapshot> snapshots = new LinkedHashMap<>();

    Directory read(String firmware, DsmTarget target, boolean refresh) {
        List<Feed> sources = config.feeds(firmware);
        if (sources.isEmpty()) return Directory.NONE;
        if (target.unique() == null) return unavailable("第三方目录需要完整目标机型。");
        Key key = new Key(firmware,
            target,
            sources
                .stream()
                .map(f -> f.id() + "/" + f.revision())
                .toList());
        long now = System.currentTimeMillis();
        Snapshot selected;
        if (refresh &&
            !TransactionSynchronizationManager.isActualTransactionActive()) {
            ExternalFeedResultDto result;
            try {
                result = feeds.resolve(firmware, "chs", target);
            } catch (ServiceException invalid) {
                return invalidate(key);
            }
            if (!sources.equals(config.feeds(firmware))) return invalidate(key);
            selected = snapshot(result, now);
            synchronized (snapshots) {
                Snapshot latest = snapshots.get(key);
                if (latest != null && latest.checked() > now) return unavailable("同一目标的目录已更新，请重试。");
                snapshots.remove(key);
                if (snapshots.size() >= TARGETS) snapshots.remove(snapshots.keySet().iterator().next());
                snapshots.put(key, selected);
            }
        } else {
            synchronized (snapshots) {
                selected = snapshots.get(key);
            }
        }
        if (selected == null ||
            selected.checked() > now ||
            selected.checked() < System.currentTimeMillis() - TTL) {
            return unavailable("缺少五分钟内的第三方目录，请重新检查目标设备的依赖。");
        }
        Directory directory = selected.directory();
        if (directory.items().isEmpty()) return directory;
        Set<String> reserved = new HashSet<>();
        for (String id : packages.reservedPackageIds())
            reserved.add(id.toLowerCase(Locale.ROOT));
        Map<String, Entry> filtered = new HashMap<>(directory.items());
        filtered
            .keySet()
            .removeIf(id -> reserved.contains(id.toLowerCase(Locale.ROOT)));
        return new Directory(directory.checked(),
            filtered,
            directory.warning());
    }

    private Directory invalidate(Key key) {
        synchronized (snapshots) {
            snapshots.remove(key);
        }
        return unavailable("第三方目录不可用或源修订已变化，请重试。");
    }

    private static Directory unavailable(String message) {
        return new Directory(false, Map.of(), message);
    }

    private static Snapshot snapshot(ExternalFeedResultDto result,
        long started) {
        long oldest = started;
        long now = System.currentTimeMillis();
        Set<String> live = new HashSet<>();
        for (Status status : result.sources()) {
            if ("LIVE".equals(status.outcome()) &&
                status.fetchedAt() != null &&
                status.fetchedAt() >= now - TTL &&
                status.fetchedAt() <= now) {
                live.add(status.id());
                oldest = Math.min(oldest, status.fetchedAt());
            }
        }
        int budget = 1024 * 1024;
        Map<String, Entry> entries = new HashMap<>();
        for (Selection selection : result.selections()) {
            if (!live.contains(selection.sourceId())) continue;
            JsonNode original = selection.item().original();
            Map<String, String> declarations = new HashMap<>();
            for (Map.Entry<String, String> field : FIELDS.entrySet()) {
                JsonNode value = original.path(field.getKey());
                if (value.isMissingNode() || value.isNull()) value =
                    original.path(field.getValue());
                if (value.isMissingNode() || value.isNull()) continue;
                String text = value.isTextual() ? value.textValue() : "?";
                declarations.put(field.getValue(), text);
                budget -= text.length();
            }
            if (budget < 0 || entries.size() >= 4096) {
                return new Snapshot(started,
                    unavailable("第三方依赖目录超出安全读取上限。"));
            }
            entries.put(selection.item().packageId(),
                new Entry(selection.sourceName(),
                    selection.item().version(),
                    Map.copyOf(declarations)));
        }
        String warning =
            live.size() == result.sources().size() && !live.isEmpty()
                ? null
                : "部分第三方目录不可用，故障备用目录不作为放行依据。";
        return new Snapshot(oldest,
            new Directory(!live.isEmpty(), Map.copyOf(entries), warning));
    }
}

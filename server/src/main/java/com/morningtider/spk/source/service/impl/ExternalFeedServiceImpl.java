package com.morningtider.spk.source.service.impl;

import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.component.FeedAdapter;
import com.morningtider.spk.source.component.LiveDirectoryReader;
import com.morningtider.spk.source.component.LiveDirectoryReader.Read;
import com.morningtider.spk.source.component.PublicFeedParser;
import com.morningtider.spk.source.dto.ExternalFeedDto;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.dto.ExternalFeedResultDto.Selection;
import com.morningtider.spk.source.dto.ExternalFeedResultDto.Status;
import com.morningtider.spk.source.dto.FeedProbeDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalFeedService;
import jakarta.annotation.Resource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理公开第三方源。群晖直连安装包，不走导入、审核或本地存储流程。
 */
@Service
public class ExternalFeedServiceImpl implements ExternalFeedService {

    @Resource
    private ExternalSourceConfigMapper sources;

    @Resource
    private ExternalCatalogService catalogs;

    @Resource
    private FeedAdapter adapter;

    @Resource
    private LiveDirectoryReader reader;

    @Resource
    private PackageStore packages;

    @Override
    public ExternalFeedDto settings(String id) {
        return settings(required(id));
    }

    private Feed required(String id) {
        Feed feed = sources.feed(id);
        if (feed == null) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_MISSING);
        return feed;
    }

    private ExternalFeedDto settings(Feed feed) {
        String revision = feed.revision();
        if (revision == null) {
            String identity = String.join("\n",
                feed.id(),
                feed.url(),
                feed.firmware(),
                feed.name());
            revision = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
        }
        return new ExternalFeedDto(feed.enabled(),
            feed.priority(),
            feed.allowIds().lines().toList(),
            feed.denyIds().lines().toList(),
            feed.fallback(),
            revision,
            adapter.decode(feed.adapterJson()));
    }

    @Override
    @Transactional
    public ExternalFeedDto save(String id,
        ExternalFeedDto rule,
        boolean confirmed) {
        Feed saved = draft(id, rule, confirmed, false);
        sources.saveFeed(saved);
        sources.saveAdapter(saved);
        return settings(saved);
    }

    @Override
    public FeedProbeDto test(String id, ExternalFeedDto rule) {
        return adapter.test(draft(id, rule, true, true));
    }

    private Feed draft(String id,
        ExternalFeedDto rule,
        boolean confirmed,
        boolean testing) {
        Feed prior = required(id);
        if (!Objects.equals(settings(prior).revision(), rule.revision())) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_FEED_CHANGED);
        }
        if (rule.priority() < 1 ||
            rule.priority() > 999 ||
            (rule.enabled() && !confirmed)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_FEED_INVALID);
        }
        if (rule.enabled() || testing) {
            catalogs.validateSource(prior.url(), prior.firmware());
            if (sources.findToken(id, prior.url()) != null ||
                PublicFeedParser.privateLink(URI.create(prior.url()))) {
                throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_FEED_PRIVATE);
            }
        }
        return new Feed(id,
            prior.name(),
            prior.url(),
            prior.firmware(),
            rule.enabled(),
            rule.priority(),
            ids(rule.allowIds()),
            ids(rule.denyIds()),
            rule.fallback(),
            UUID.randomUUID().toString(),
            adapter.encode(rule.adapter()));
    }

    private String ids(List<String> values) {
        if (values == null ||
            values.size() > 2000 ||
            values
                .stream()
                .anyMatch(value ->
                        value == null ||
                        !PublicFeedParser.PACKAGE_ID.matcher(value).matches())) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_FEED_INVALID);
        }
        return values.stream().distinct().collect(Collectors.joining("\n"));
    }

    private record Choice(Feed source, DsmExternalPackageVo item) {}

    @Override
    public ExternalFeedResultDto resolve(String firmware,
        String language,
        DsmTarget target) {
        List<Feed> feeds = sources.feeds(firmware);
        if (feeds.isEmpty()) return new ExternalFeedResultDto(List.of(),
            List.of());
        Map<String, Read> results = reader.read(feeds,
            target,
            language.matches("[a-zA-Z]{3}")
                ? language.toLowerCase(Locale.ROOT)
                : "chs");
        // 网络请求期间管理员可能已经关停或更改了来源。
        Set<Feed> current = new HashSet<>(sources.feeds(firmware));
        Set<String> reserved = packages
            .reservedPackageIds()
            .stream()
            .map(this::key)
            .collect(Collectors.toSet());
        Map<String, Choice> chosen = new LinkedHashMap<>();
        for (Feed feed : feeds) {
            if (!current.contains(feed)) continue;
            Set<String> allow = feed
                .allowIds()
                .lines()
                .map(this::key)
                .collect(Collectors.toSet());
            Set<String> deny = feed
                .denyIds()
                .lines()
                .map(this::key)
                .collect(Collectors.toSet());
            for (DsmExternalPackageVo item : results
                .get(feed.id())
                .directory()
                .items()) {
                String id = key(item.packageId());
                if (reserved.contains(id) ||
                    deny.contains(id) ||
                    (!allow.isEmpty() && !allow.contains(id))) continue;
                chosen.merge(id, new Choice(feed, item), this::prefer);
            }
        }
        List<Selection> selections = new ArrayList<>();
        Map<String, Integer> offered = new LinkedHashMap<>();
        for (Choice choice : chosen.values()) {
            Feed source = choice.source();
            offered.merge(source.id(), 1, Integer::sum);
            selections.add(new Selection(source.id(), source.name(), choice.item()));
        }
        List<Status> statuses = new ArrayList<>();
        for (Feed feed : feeds) {
            if (!current.contains(feed)) continue;
            Read result = results.get(feed.id());
            statuses.add(new Status(feed.id(),
                    feed.name(),
                    feed.priority(),
                    result.outcome(),
                    result.message(),
                    result.fetchedAt(),
                    result.directory().total(),
                    result.directory().items().size(),
                    offered.getOrDefault(feed.id(), 0)));
        }
        return new ExternalFeedResultDto(selections, statuses);
    }

    private String key(String id) {
        return id.toLowerCase(Locale.ROOT);
    }

    /** 优先级数值小的优先，同级选择较高数字版本，平局沿用稳定的来源顺序。 */
    private Choice prefer(Choice first, Choice second) {
        int order = Integer.compare(first.source().priority(),
            second.source().priority());
        if (order == 0) order = SpkVersion.compare(second.item().version(),
            first.item().version());
        return order > 0 ? second : first;
    }
}

package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.DependencyCatalog;
import com.morningtider.spk.platform.dto.DependencyCatalog.Entry;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto.Activity;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto.Transfer;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import com.morningtider.spk.platform.entity.DependencySourcesDo;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.mapper.DependencySourcesMapper;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.impl.DependencyCatalogs.View;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 对平台与 Worker 共用的部署目录进行授权校验，禁止从流水线指定外部地址。
 */
@Service
public class DependencySourcesServiceImpl implements DependencySourcesService {

    private static final ObjectMapper JSON = DependencyCatalogs.JSON;
    private static final String SUMMARY = "[dependency-summary] ";
    private static final ObjectReader TRANSFERS = JSON.readerFor(new TypeReference<List<Transfer>>() {})
        // 旧 Worker 缺少 ecosystem。其他字段在 Transfer 上逐一标记为必填。
        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    @Resource
    private DependencySourcesMapper storage;

    @Resource
    private DeploymentProxies approved;

    @Resource
    private NetworkRoutes networkRoutes;

    @Resource
    private DependencyCatalogs catalogs;

    @Override
    public long policyRevision() {
        return storage.current().revision();
    }

    @Override
    public DependencySources probeSnapshot(String catalog,
        String ecosystem,
        Route route) {
        DependencySourcesDo row = storage.current();
        View current = catalogs.active(row);
        if (!current.ready() || !current.digest().equals(catalog)) throw stale();
        if (ecosystem == null ||
            ecosystem.startsWith("tool-") ||
            route == null ||
            route.source() == null) throw invalid();
        // 旧清单或未单独选择文件源时，NuGet 包文件沿用 V3 仓库的完整路径。
        Repository source = current.enabled().get(route.source());
        boolean inherited =
            "nuget-files".equals(ecosystem) &&
            ((source != null && "nuget".equals(source.ecosystem())) ||
                ("@official".equals(route.source()) &&
                    current.managedCatalog() == null));
        List<Group> selection = List.of(new Group(inherited ? "nuget" : ecosystem, List.of(route)));
        validate(selection, current);
        return new DependencySources(Math.max(1L, row.revision()),
            catalogs.fingerprint(),
            selection,
            current.managedCatalog());
    }

    @Override
    public DependencyTimeout timeout(String ecosystem) {
        if (catalogs.ecosystem(ecosystem) == null) throw invalid();
        DependencySourcesMapper.TimeoutRow row = storage.timeout(ecosystem);
        return row == null
            ? DependencyTimeout.DEFAULT
            : new DependencyTimeout(row.revision(),
                  row.connectSeconds(),
                  row.fileSeconds());
    }

    @Override
    @Transactional
    public DependencyTimeout saveTimeout(String ecosystem,
        DependencyTimeout input,
        String actor) {
        if (catalogs.ecosystem(ecosystem) == null) throw invalid();
        if (storage.saveTimeout(ecosystem,
                input.revision(),
                input.connectSeconds(),
                input.fileSeconds(),
                actor,
                System.currentTimeMillis()) != 1) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_TIMEOUT_STALE);
        return timeout(ecosystem);
    }

    @Override
    public DependencyCatalog catalog() {
        return catalogs.active(storage.current()).directory();
    }

    @Override
    @Transactional
    public DependencyCatalog saveCatalog(DependencyCatalog input,
        String actor) {
        if (storage.lock() != 1) throw stale();
        DependencySourcesDo row = storage.current();
        return catalogs.save(row, parse(row), input, actor);
    }

    @Override
    public Repository verificationSource(String catalog,
        String ecosystem,
        Route route) {
        View current = catalogs.active(storage.current());
        if (!current.digest().equals(catalog)) throw stale();
        Ecosystem group = catalogs.ecosystem(ecosystem);
        if (group == null ||
            route == null ||
            !validProxy(route.proxy()) ||
            route.source() == null) throw invalid();
        if ("@official".equals(route.source())) return new Repository("@official",
            ecosystem,
            "OFFICIAL",
            "https://" + group.origin() + group.prefix(),
            false);
        return current
            .directory()
            .repositories()
            .stream()
            .filter(item ->
                    route.source().equals(item.id()) &&
                    ecosystem.equals(item.ecosystem()))
            .map(Entry::repository)
            .findFirst()
            .orElseThrow(this::invalid);
    }

    @Override
    public NetworkRoutes.Check check(String catalog,
        String ecosystem,
        Route route) {
        Repository source = verificationSource(catalog, ecosystem, route);
        String base =
            source.base() + ("@official".equals(source.id()) ? "/" : "");
        return networkRoutes.probeDependency(URI.create(base),
            route.proxy(),
            ecosystem.startsWith("tool-"),
            timeout(ecosystem).connectSeconds());
    }

    @Override
    @Transactional
    public void recordTransfers(String task, String attempt, String summary) {
        if (summary == null ||
            !summary.startsWith(SUMMARY) ||
            summary.length() > 32768) return;
        List<Transfer> transfers = parseTransfers(summary.substring(SUMMARY.length()));
        if (transfers.isEmpty() ||
            transfers.size() > catalogs.ecosystems().size() * 8) return;
        View current = catalogs.active(storage.current());
        if (!transfers.stream().allMatch(item -> validTransfer(item, current))) return;
        try {
            storage.saveActivity(task,
                attempt,
                System.currentTimeMillis(),
                JSON.writeValueAsString(transfers));
            storage.pruneActivity();
        } catch (IOException ignored) {
            // 可选统计缺失不改变已核验的构建结果。
        }
    }

    private List<Transfer> parseTransfers(String json) {
        try {
            List<Transfer> transfers = TRANSFERS.readValue(json);
            return transfers == null ? List.of() : transfers;
        } catch (IOException ignored) {
            // 旧版或被日志长度限制截断的报告不参与统计。
            return List.of();
        }
    }

    private boolean validTransfer(Transfer transfer, View current) {
        if (transfer == null ||
            transfer.source() == null ||
            transfer.origin() == null ||
            transfer.requests() < 1 ||
            transfer.requests() > 10_000_000 ||
            transfer.successes() < 0 ||
            transfer.successes() > transfer.requests() ||
            transfer.transientFailures() < 0 ||
            transfer.transientFailures() >
                transfer.requests() - transfer.successes() ||
            transfer.bytes() < 0 ||
            transfer.bytes() > 1L << 45 ||
            transfer.elapsedMillis() < 0 ||
            transfer.elapsedMillis() > 86_400_000 ||
            !validProxy(transfer.proxy())) return false;
        // 从 V3 私仓读取的文件也按文件计数，保留私仓原本的授权和路径绑定。
        if (transfer.ecosystem() != null &&
            (!Set.of("nuget", "nuget-files").contains(transfer.ecosystem()) ||
                !catalogs
                    .ecosystem(transfer.ecosystem())
                    .origin()
                    .equals(transfer.origin()))) return false;
        Repository source = current.enabled().get(transfer.source());
        if (source != null &&
            "nuget".equals(transfer.ecosystem()) &&
            !"nuget".equals(source.ecosystem())) return false;
        return catalogs
            .ecosystems()
            .stream()
            .anyMatch(group ->
                    group.origin().equals(transfer.origin()) &&
                    ("@official".equals(transfer.source()) ||
                        (source != null &&
                            group.id().equals(source.ecosystem()))));
    }

    private boolean validProxy(String proxy) {
        return (proxy != null &&
            ("@direct".equals(proxy) ||
                "@inherit".equals(proxy) ||
                approved.names().contains(proxy)));
    }

    @Override
    public DependencyDirectoryDto read() {
        DependencySourcesDo row = storage.current();
        List<Group> groups = parse(row);
        View current = catalogs.active(row);
        return new DependencyDirectoryDto(row.revision(),
            current.digest(),
            groups,
            catalogs.ecosystems(),
            List.copyOf(current.enabled().values()),
            approved.names().stream().sorted().toList(),
            !current.ready() || (!groups.isEmpty() && !current.matches(row)),
            storage
                .activity()
                .stream()
                .map(item ->
                    new Activity(item.reportedAt(),
                        parseTransfers(item.samplesJson()),
                        item.workerName()))
                .toList());
    }

    @Override
    @Transactional
    public DependencyDirectoryDto save(DependencySources policy, String actor) {
        if (storage.lock() != 1) throw stale();
        View current = catalogs.active(storage.current());
        if (!current.digest().equals(policy.catalog())) throw stale();
        if (!current.ready() &&
            policy.groups() != null &&
            !policy.groups().isEmpty()) throw stale();
        validate(policy.groups(), current);
        try {
            if (storage.save(policy.revision(),
                    current.digest(),
                    JSON.writeValueAsString(policy.groups()),
                    actor,
                    System.currentTimeMillis()) != 1) throw stale();
            return read();
        } catch (IOException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_CONFIG);
        }
    }

    @Override
    public List<Endpoint> metadata(String template, String route, Proxy proxy) {
        DependencySourcesDo row = storage.current();
        List<Group> groups = parse(row);
        View current = catalogs.active(row);
        List<Endpoint> destinations = new ArrayList<>();
        for (ToolMetadata provider : ToolMetadata.values()) {
            if (!provider.supports(template)) continue;
            for (Group group : groups) {
                if (!provider.ecosystem().id().equals(group.ecosystem())) continue;
                if (!current.matches(row)) throw stale();
                validate(List.of(group), current);
                for (Route item : group.routes()) {
                    String base = "@official".equals(item.source())
                        ? provider.url("")
                        : current.enabled().get(item.source()).base();
                    boolean inherit = "@inherit".equals(item.proxy());
                    destinations.add(new Endpoint(provider.ecosystem().origin(),
                            base,
                            inherit
                                ? route
                                : "@direct".equals(item.proxy())
                                  ? "direct"
                                  : "proxy:" + item.proxy(),
                            inherit
                                ? proxy
                                : approved.resolve(item.proxy(), null)));
                }
            }
        }
        return List.copyOf(destinations);
    }

    private List<Group> workerGroups(DependencySourcesDo row) {
        return parse(row)
            .stream()
            .filter(group -> !group.ecosystem().startsWith("tool-"))
            .toList();
    }

    @Override
    public DependencySources snapshot() {
        DependencySourcesDo row = storage.current();
        List<Group> groups = workerGroups(row);
        if (groups.isEmpty()) return null;
        View current = catalogs.active(row);
        if (!current.matches(row)) throw stale();
        validate(groups, current);
        return new DependencySources(row.revision(),
            catalogs.fingerprint(),
            groups,
            current.managedCatalog());
    }

    @Override
    public boolean compatible(String fingerprint, boolean managed) {
        DependencySourcesDo row = storage.current();
        if (workerGroups(row).isEmpty()) return true;
        return (catalogs.fingerprint().equals(fingerprint) &&
            (row.catalogRevision() == 0 || managed) &&
            catalogs.active(row).matches(row));
    }

    private List<Group> parse(DependencySourcesDo row) {
        try {
            return JSON.readValue(row.groupsJson(), new TypeReference<>() {});
        } catch (IOException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_CONFIG);
        }
    }

    private void validate(List<Group> groups, View current) {
        if (groups == null || groups.size() > catalogs.ecosystems().size()) throw invalid();
        Map<String, Set<String>> hosts = new HashMap<>();
        for (Group group : groups) {
            if (group == null ||
                catalogs.ecosystem(group.ecosystem()) == null ||
                hosts.containsKey(group.ecosystem()) ||
                group.routes() == null ||
                group.routes().isEmpty() ||
                group.routes().size() > 8) throw invalid();
            if ("nuget-files".equals(group.ecosystem()) &&
                current.managedCatalog() == null) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_REQUIRED);
            Set<String> targets = new HashSet<>();
            hosts.put(group.ecosystem(), targets);
            Set<Route> unique = new HashSet<>();
            for (Route route : group.routes()) {
                if (route == null ||
                    !unique.add(route) ||
                    !validProxy(route.proxy())) throw invalid();
                if ("@official".equals(route.source())) {
                    targets.add(catalogs.ecosystem(group.ecosystem()).origin());
                } else {
                    Repository repo = current.enabled().get(route.source());
                    if (repo == null ||
                        !group.ecosystem().equals(repo.ecosystem())) throw invalid();
                    targets.add(URI.create(repo.base()).getHost());
                }
            }
        }
        // Maven 的独立校验要求主源和校验源的所有备选主机互不重叠。
        Set<String> primary = hosts.getOrDefault("maven",
            Set.of(catalogs.ecosystem("maven").origin()));
        Set<String> secondary = hosts.getOrDefault("maven-check",
            Set.of(catalogs.ecosystem("maven-check").origin()));
        if (primary.stream().anyMatch(secondary::contains)) throw invalid();
    }

    private ResourceFetchException stale() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_STALE);
    }

    private ResourceFetchException invalid() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_INVALID);
    }
}

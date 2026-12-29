package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto.Activity;
import com.morningtider.spk.platform.dto.DependencyDirectoryDto.Transfer;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import com.morningtider.spk.platform.entity.DependencySourcesDo;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.mapper.DependencySourcesMapper;
import com.morningtider.spk.platform.service.DependencySourcesService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 对平台与 Worker 共用的部署目录进行授权校验，禁止从流水线指定外部地址。
 */
@Service
public class DependencySourcesServiceImpl implements DependencySourcesService {

    private record Catalog(List<Ecosystem> ecosystems,
        List<Repository> repositories) {}

    private static final Pattern BASE = Pattern.compile("https://[a-z0-9.-]{1,253}(?::[1-9][0-9]{0,4})?(?:/[A-Za-z0-9_~-][A-Za-z0-9_.~-]*)*");
    private static final ObjectMapper JSON = JsonMapper.builder()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();
    private static final String SUMMARY = "[dependency-summary] ";
    private static final ObjectReader TRANSFERS = JSON.readerFor(new TypeReference<List<Transfer>>() {})
        .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .with(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
        .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    @Resource
    private DependencySourcesMapper storage;

    @Resource
    private DeploymentProxies approved;

    @Resource
    private NetworkRoutes networkRoutes;

    @Value("${SPK_DEPENDENCY_REPOSITORIES:}")
    private String additions;

    private final Map<String, Ecosystem> ecosystems = new HashMap<>();
    private final Map<String, Repository> repositories = new HashMap<>();
    private Catalog catalog;
    private String digest;

    @PostConstruct
    void initialize() {
        try {
            byte[] data = new ClassPathResource("dependency-sources.json").getContentAsByteArray();
            byte[] extra = additions.strip().getBytes(StandardCharsets.UTF_8);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(data);
            sha.update((byte) 0);
            digest = HexFormat.of().formatHex(sha.digest(extra));
            Catalog defaults = JSON.readValue(data, Catalog.class);
            List<Ecosystem> options = new ArrayList<>(defaults.ecosystems());
            for (ToolMetadata entry : ToolMetadata.values())
                options.add(entry.ecosystem());
            for (Ecosystem item : options) {
                ecosystems.put(item.id(), item);
            }
            List<Repository> all = new ArrayList<>(defaults.repositories());
            all.add(new Repository("tool-npm-cn",
                    "tool-npm",
                    "DOMESTIC",
                    "https://registry.npmmirror.com",
                    false));
            if (extra.length > 0) {
                List<Repository> more = JSON.readValue(extra,
                    new TypeReference<>() {});
                if (more == null || more.size() > 128) throw new IllegalArgumentException();
                all.addAll(more);
            }
            for (Repository item : all) {
                if (item == null ||
                    item.id() == null ||
                    !item.id().matches("[a-zA-Z0-9_-]{1,64}") ||
                    repositories.put(item.id(), item) != null ||
                    !ecosystems.containsKey(item.ecosystem()) ||
                    !("DOMESTIC".equals(item.kind()) ||
                        "PRIVATE".equals(item.kind())) ||
                    item.credential() == null ||
                    (item.ecosystem().startsWith("tool-") &&
                        item.credential()) ||
                    (item.credential() && !"PRIVATE".equals(item.kind())) ||
                    item.base() == null ||
                    item.base().length() > 512 ||
                    !BASE.matcher(item.base()).matches()) {
                    throw new IllegalArgumentException();
                }
                URI base = URI.create(item.base());
                if (base.getHost() == null ||
                    base.getHost().endsWith(".") ||
                    base.getPort() > 65535) {
                    throw new IllegalArgumentException();
                }
                for (String part : base.getHost().split("\\.")) {
                    if (part.length() > 63) throw new IllegalArgumentException();
                }
            }
            catalog = new Catalog(List.copyOf(options), List.copyOf(all));
        } catch (IOException
            | IllegalArgumentException
            | NoSuchAlgorithmException error) {
            // 禁止配置值经 JSON 解析错误进入日志。
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_CONFIG);
        }
    }

    @Override
    public NetworkRoutes.Check check(String catalog,
        String ecosystem,
        Route route) {
        if (!digest.equals(catalog)) throw stale();
        if (route.source() == null || route.proxy() == null) throw invalid();
        validate(List.of(new Group(ecosystem, List.of(route))));
        Ecosystem group = ecosystems.get(ecosystem);
        String base = "@official".equals(route.source())
            ? "https://" + group.origin() + group.prefix() + "/"
            : repositories.get(route.source()).base();
        if (ecosystem.startsWith("tool-")) return networkRoutes.probeMetadata(URI.create(base),
            route.proxy());
        return networkRoutes.probeDependency(URI.create(base), route.proxy());
    }

    @Override
    @Transactional
    public void recordTransfers(String task, String attempt, String summary) {
        if (summary == null ||
            !summary.startsWith(SUMMARY) ||
            summary.length() > 32768) return;
        List<Transfer> transfers = parseTransfers(summary.substring(SUMMARY.length()));
        if (transfers.isEmpty() ||
            transfers.size() > ecosystems.size() * 8 ||
            !transfers.stream().allMatch(this::validTransfer)) return;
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

    private boolean validTransfer(Transfer transfer) {
        if (transfer == null ||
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
        Repository source = repositories.get(transfer.source());
        return catalog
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
        return new DependencyDirectoryDto(row.revision(),
            digest,
            groups,
            catalog.ecosystems(),
            catalog.repositories(),
            approved.names().stream().sorted().toList(),
            !groups.isEmpty() && !digest.equals(row.catalog()),
            storage
                .activity()
                .stream()
                .map(item ->
                    new Activity(item.reportedAt(),
                        parseTransfers(item.samplesJson())))
                .toList());
    }

    @Override
    @Transactional
    public DependencyDirectoryDto save(DependencySources policy, String actor) {
        if (!digest.equals(policy.catalog())) throw stale();
        validate(policy.groups());
        try {
            if (storage.save(policy.revision(),
                    digest,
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
        List<Endpoint> destinations = new ArrayList<>();
        for (ToolMetadata provider : ToolMetadata.values()) {
            if (!provider.supports(template)) continue;
            for (Group group : groups) {
                if (!provider.ecosystem().id().equals(group.ecosystem())) continue;
                if (!digest.equals(row.catalog())) throw stale();
                validate(List.of(group));
                for (Route item : group.routes()) {
                    String base = "@official".equals(item.source())
                        ? provider.url("")
                        : repositories.get(item.source()).base();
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
        if (!digest.equals(row.catalog())) throw stale();
        validate(groups);
        return new DependencySources(row.revision(), digest, groups);
    }

    @Override
    public boolean compatible(String fingerprint) {
        DependencySourcesDo row = storage.current();
        return (workerGroups(row).isEmpty() ||
            (digest.equals(fingerprint) && digest.equals(row.catalog())));
    }

    private List<Group> parse(DependencySourcesDo row) {
        try {
            return JSON.readValue(row.groupsJson(), new TypeReference<>() {});
        } catch (IOException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_CONFIG);
        }
    }

    private void validate(List<Group> groups) {
        if (groups == null || groups.size() > ecosystems.size()) throw invalid();
        Map<String, Set<String>> hosts = new HashMap<>();
        for (Group group : groups) {
            if (group == null ||
                !ecosystems.containsKey(group.ecosystem()) ||
                hosts.containsKey(group.ecosystem()) ||
                group.routes() == null ||
                group.routes().isEmpty() ||
                group.routes().size() > 8) throw invalid();
            Set<String> targets = new HashSet<>();
            hosts.put(group.ecosystem(), targets);
            Set<Route> unique = new HashSet<>();
            for (Route route : group.routes()) {
                if (route == null ||
                    !unique.add(route) ||
                    !validProxy(route.proxy())) throw invalid();
                if ("@official".equals(route.source())) {
                    targets.add(ecosystems.get(group.ecosystem()).origin());
                } else {
                    Repository repo = repositories.get(route.source());
                    if (repo == null ||
                        !group.ecosystem().equals(repo.ecosystem())) throw invalid();
                    targets.add(URI.create(repo.base()).getHost());
                }
            }
        }
        // Maven 的独立校验要求主源和校验源的所有备选主机互不重叠。
        Set<String> primary = hosts.getOrDefault("maven",
            Set.of(ecosystems.get("maven").origin()));
        Set<String> secondary = hosts.getOrDefault("maven-check",
            Set.of(ecosystems.get("maven-check").origin()));
        if (primary.stream().anyMatch(secondary::contains)) throw invalid();
    }

    private ResourceFetchException stale() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_STALE);
    }

    private ResourceFetchException invalid() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_INVALID);
    }
}

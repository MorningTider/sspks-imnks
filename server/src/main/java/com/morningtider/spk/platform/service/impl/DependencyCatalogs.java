package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.DependencyCatalog;
import com.morningtider.spk.platform.dto.DependencyCatalog.Entry;
import com.morningtider.spk.platform.dto.DependencySources.Ecosystem;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.entity.DependencySourcesDo;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.mapper.DependencySourcesMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 将只读部署目录与工作台保存的来源合并，按同一次 SQL 读取冻结配置。
 * 旧授权摘要用于 Worker 能力协商，独立的内容摘要绑定已领取的任务。
 */
@Component
@DependsOnDatabaseInitialization
class DependencyCatalogs {

    private record Defaults(List<Ecosystem> ecosystems,
        List<Repository> repositories) {}

    record View(DependencyCatalog directory,
        Map<String, Repository> enabled,
        boolean ready) {
        String digest() {
            return directory.catalog();
        }

        String managedCatalog() {
            return directory.revision() == 0 ? null : digest();
        }

        boolean matches(DependencySourcesDo row) {
            return ready && digest().equals(row.catalog());
        }
    }

    private static final Pattern BASE = Pattern.compile("https://[a-z0-9.-]{1,253}(?::[1-9][0-9]{0,4})?(?:/[A-Za-z0-9_~-][A-Za-z0-9_.~-]*)*");
    static final ObjectMapper JSON = JsonMapper.builder()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .build();

    @Resource
    private DependencySourcesMapper storage;

    @Resource
    private NetworkCatalogFiles files;

    @Value("${SPK_DEPENDENCY_REPOSITORIES:}")
    private String additions;

    private final Map<String, Ecosystem> ecosystems = new LinkedHashMap<>();
    private final Map<String, Repository> builtin = new LinkedHashMap<>();
    private String fingerprint;

    @PostConstruct
    void initialize() {
        try {
            byte[] data = new ClassPathResource("dependency-sources.json").getContentAsByteArray();
            byte[] extra = additions.strip().getBytes(StandardCharsets.UTF_8);
            MessageDigest sha = sha256();
            sha.update(data);
            sha.update((byte) 0);
            fingerprint = HexFormat.of().formatHex(sha.digest(extra));
            Defaults defaults = JSON.readValue(data, Defaults.class);
            List<Ecosystem> options = new ArrayList<>(defaults.ecosystems());
            options.add(new Ecosystem("packagist",
                    "PHP · 运行依赖元数据",
                    ToolMetadata.PACKAGIST.ecosystem().origin(),
                    ""));
            options.add(new Ecosystem("nuget-files",
                    ".NET · NuGet 包文件",
                    "api.nuget.org",
                    "/v3-flatcontainer"));
            for (ToolMetadata entry : ToolMetadata.values())
                options.add(entry.ecosystem());
            for (Ecosystem item : options) ecosystems.put(item.id(), item);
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
                check(item);
                if (builtin.put(item.id(), item) != null) throw new IllegalArgumentException();
            }
        } catch (IOException
            | IllegalArgumentException
            | ResourceFetchException error) {
            // 解析错误可能包含原始配置，禁止在日志中输出输入内容。
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_CONFIG);
        }
        restore();
    }

    void restore() {
        DependencySourcesDo row = storage.current();
        if (row.catalogRevision() == 0) return;
        View view = active(row);
        if (view.ready()) publish(row.catalogDigest(),
            row.catalogContent().getBytes(StandardCharsets.UTF_8));
    }

    private void publish(String digest, byte[] data) {
        try {
            files.publish(digest, data);
        } catch (BuildException e) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_STORAGE,
                e);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String hash(byte[] data) {
        return HexFormat.of().formatHex(sha256().digest(data));
    }

    String fingerprint() {
        return fingerprint;
    }

    List<Ecosystem> ecosystems() {
        return List.copyOf(ecosystems.values());
    }

    Ecosystem ecosystem(String id) {
        return ecosystems.get(id);
    }

    private void check(Repository item) {
        if (item == null ||
            item.id() == null ||
            !item.id().matches("[a-zA-Z0-9_-]{1,64}") ||
            !ecosystems.containsKey(item.ecosystem()) ||
            !("DOMESTIC".equals(item.kind()) || "PRIVATE".equals(item.kind())) ||
            item.credential() == null ||
            (item.credential() &&
                (item.ecosystem().startsWith("tool-") ||
                    !"PRIVATE".equals(item.kind()))) ||
            item.base() == null ||
            item.base().length() > 512 ||
            !BASE.matcher(item.base()).matches()) throw invalid();
        URI base = URI.create(item.base());
        if (base.getHost() == null ||
            base.getHost().endsWith(".") ||
            base.getPort() > 65535) throw invalid();
        for (String part : base.getHost().split("[.]"))
            if (part.length() > 63) throw invalid();
    }

    private View view(DependencyCatalog catalog, boolean ready) {
        if (catalog.repositories() == null ||
            catalog.repositories().size() > builtin.size() + 128) throw invalid();
        Map<String, Repository> enabled = new LinkedHashMap<>();
        Set<String> ids = new HashSet<>();
        Set<String> addresses = new HashSet<>();
        for (Repository base : builtin.values())
            addresses.add(base.ecosystem() + " " + base.base());
        for (Entry item : catalog.repositories()) {
            if (item == null ||
                item.enabled() == null ||
                item.builtin() == null ||
                !ids.add(item.id())) throw invalid();
            Repository repository = item.repository();
            check(repository);
            Repository original = builtin.get(item.id());
            if (item.builtin()) {
                if (!repository.equals(original)) throw invalid();
            } else if (original != null ||
                !addresses.add(item.ecosystem() + " " + item.base())) throw invalid();
            if (item.enabled()) enabled.put(item.id(), repository);
        }
        if (!ids.containsAll(builtin.keySet())) throw invalid();
        return new View(catalog, enabled, ready);
    }

    private List<Entry> mergeDefaults(List<Entry> previous) {
        Set<String> disabled = new HashSet<>();
        for (Entry item : previous)
            if (item.builtin() && !item.enabled()) disabled.add(item.id());
        List<Entry> result = new ArrayList<>();
        for (Repository item : builtin.values())
            result.add(new Entry(item.id(),
                    item.ecosystem(),
                    item.base(),
                    item.kind(),
                    item.credential(),
                    true,
                    !disabled.contains(item.id())));
        for (Entry item : previous) {
            if (!item.builtin() &&
                !builtin.containsKey(item.id()) &&
                builtin
                    .values()
                    .stream()
                    .noneMatch(repo ->
                            repo.ecosystem().equals(item.ecosystem()) &&
                            repo.base().equals(item.base()))) result.add(item);
        }
        return List.copyOf(result);
    }

    View active(DependencySourcesDo row) {
        if (row.catalogRevision() == 0) return view(new DependencyCatalog(0,
                files.enabled(),
                fingerprint,
                mergeDefaults(List.of())),
            true);
        try {
            byte[] bytes = row
                .catalogContent()
                .getBytes(StandardCharsets.UTF_8);
            if (bytes.length > NetworkCatalogFiles.LIMIT ||
                !hash(bytes).equals(row.catalogDigest())) throw invalid();
            DependencyCatalog value = JSON.readValue(bytes,
                DependencyCatalog.class);
            if (value == null ||
                value.revision() != row.catalogRevision() ||
                !value.managed()) throw invalid();
            if (!fingerprint.equals(value.catalog())) {
                // 部署项变化时只展示合并草稿，原策略不能悄悄指向新的主机。
                String draft = hash((fingerprint + row.catalogDigest()).getBytes(StandardCharsets.UTF_8));
                return view(new DependencyCatalog(value.revision(),
                        files.enabled(),
                        draft,
                        mergeDefaults(value.repositories())),
                    false);
            }
            return view(new DependencyCatalog(value.revision(),
                    true,
                    row.catalogDigest(),
                    value.repositories()),
                true);
        } catch (IOException | ResourceFetchException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_STORAGE);
        }
    }

    DependencyCatalog save(DependencySourcesDo row,
        List<Group> routes,
        DependencyCatalog input,
        String actor) {
        if (!files.enabled()) throw new BuildException(BuildErrorCode.NETWORK_CATALOG_DISABLED);
        View old = active(row);
        if (input.revision() != row.catalogRevision() ||
            !old.digest().equals(input.catalog())) throw stale();
        if (!input.managed()) throw invalid();
        DependencyCatalog copy = new DependencyCatalog(input.revision() + 1,
            true,
            fingerprint,
            input.repositories());
        View next = view(copy, true);
        for (Group group : routes) {
            for (Route route : group.routes()) {
                if ("@official".equals(route.source())) continue;
                Repository source = old.enabled().get(route.source());
                if (source == null ||
                    !source.equals(next.enabled().get(route.source()))) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_IN_USE);
            }
        }
        try {
            byte[] data = JSON.writeValueAsBytes(copy);
            if (data.length > NetworkCatalogFiles.LIMIT) throw invalid();
            String hash = hash(data);
            if (storage.saveCatalog(row.catalogRevision(),
                    hash,
                    new String(data, StandardCharsets.UTF_8),
                    actor,
                    System.currentTimeMillis()) != 1) throw stale();
            if ((routes.isEmpty() || old.matches(row)) &&
                storage.bindCatalog(hash) != 1) throw stale();
            publish(hash, data);
            return new DependencyCatalog(copy.revision(),
                true,
                hash,
                List.copyOf(input.repositories()));
        } catch (IOException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_STORAGE,
                error);
        }
    }

    private static ResourceFetchException invalid() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_INVALID);
    }

    private static ResourceFetchException stale() {
        return new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_SOURCE_STALE);
    }
}

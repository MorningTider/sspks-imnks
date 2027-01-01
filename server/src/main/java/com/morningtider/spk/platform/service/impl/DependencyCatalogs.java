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
 * 预置及部署来源只初始化目录。新版完整目录独立保存，避免修改或删除的源在升级时被覆盖。
 * 旧授权摘要用于 Worker 能力协商，独立的内容摘要绑定已领取的任务。
 */
@Component
@DependsOnDatabaseInitialization
class DependencyCatalogs {

    private record Defaults(List<Ecosystem> ecosystems,
        List<Repository> repositories) {}

    static final int FORMAT = 2;
    static final String DEFAULT_ID = "@official";

    /** 持久化的 Worker 快照不包含代理或出口顺序。旧清单没有 format 字段。 */
    private record Snapshot(long revision,
        boolean managed,
        String catalog,
        List<Entry> repositories,
        Integer format) {}

    record View(long revision,
        boolean managed,
        String digest,
        List<Entry> entries,
        Map<String, Repository> enabled,
        Map<String, Repository> defaults,
        boolean ready,
        boolean v2) {
        String managedCatalog() {
            return revision == 0 ? null : digest;
        }

        boolean matches(DependencySourcesDo row) {
            return ready && digest.equals(row.catalog());
        }

        DependencyCatalog form(long policyRevision, List<Group> groups) {
            return new DependencyCatalog(revision,
                managed,
                digest,
                entries,
                FORMAT,
                policyRevision,
                groups);
        }

        Repository source(String ecosystem, String name) {
            Repository source = DEFAULT_ID.equals(name)
                ? defaults.get(ecosystem)
                : enabled.get(name);
            return source != null && source.ecosystem().equals(ecosystem)
                ? source
                : null;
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
            // 保持首版的标识和指纹，工具元数据初值取自同一份镜像清单。
            for (Repository seed : defaults.repositories()) {
                if (ToolMetadata.NPM.ecosystem()
                        .id()
                        .equals("tool-" + seed.ecosystem())) all.add(new Repository("tool-" + seed.id(),
                        ToolMetadata.NPM.ecosystem().id(),
                        seed.kind(),
                        seed.base(),
                        false));
            }
            if (extra.length > 0) {
                List<Repository> more = JSON.readValue(extra,
                    new TypeReference<>() {});
                if (more == null || more.size() > 128) throw new IllegalArgumentException();
                all.addAll(more);
            }
            for (Repository item : all) {
                check(item, false);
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

    private void check(Repository item, boolean standard) {
        if (item == null ||
            item.id() == null ||
            (!standard && !item.id().matches("[a-zA-Z0-9_-]{1,64}")) ||
            !ecosystems.containsKey(item.ecosystem()) ||
            !(standard
                ? "OFFICIAL".equals(item.kind())
                : "DOMESTIC".equals(item.kind()) ||
                  "PRIVATE".equals(item.kind())) ||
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

    private View view(Snapshot snapshot, String digest, boolean ready) {
        boolean legacy = snapshot.format() == null;
        if (!legacy && snapshot.format() != FORMAT) throw invalid();
        List<Entry> rows = snapshot.repositories();
        if (rows == null ||
            rows.size() >
                (legacy ? builtin.size() + 128 : 261 + ecosystems.size())) throw invalid();
        Map<String, Repository> enabled = new LinkedHashMap<>();
        Map<String, Repository> defaults = new LinkedHashMap<>();
        Set<String> ids = new HashSet<>();
        Set<String> official = new HashSet<>();
        Set<String> addresses = new HashSet<>();
        List<Entry> entries = new ArrayList<>();
        if (legacy) {
            for (Ecosystem ecosystem : ecosystems.values()) {
                Entry init = new Entry(DEFAULT_ID,
                    ecosystem.id(),
                    ecosystem.canonicalBase(),
                    "OFFICIAL",
                    false,
                    true,
                    true);
                entries.add(init);
                defaults.put(ecosystem.id(), init.repository());
            }
        }
        for (Entry item : rows) {
            if (item == null || item.enabled() == null || item.builtin() == null) throw invalid();
            Repository repository = item.repository();
            boolean standard = DEFAULT_ID.equals(item.id());
            check(repository, standard);
            if (!addresses.add(item.ecosystem() + " " + item.base())) throw invalid();
            if (standard) {
                if (legacy || !item.builtin() || !official.add(item.ecosystem())) throw invalid();
                if (item.enabled()) defaults.put(item.ecosystem(), repository);
            } else {
                if (!ids.add(item.id()) || ids.size() > 261) throw invalid();
                if (legacy) {
                    Repository seed = builtin.get(item.id());
                    if (item.builtin() ? !repository.equals(seed) : seed != null) throw invalid();
                }
                if (item.enabled()) enabled.put(item.id(), repository);
            }
            entries.add(item);
        }
        if (legacy && !ids.containsAll(builtin.keySet())) throw invalid();
        return new View(snapshot.revision(),
            files.enabled(),
            digest,
            List.copyOf(entries),
            enabled,
            defaults,
            ready,
            !legacy);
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
        if (row.catalogRevision() == 0) return view(new Snapshot(0,
                files.enabled(),
                fingerprint,
                mergeDefaults(List.of()),
                null),
            fingerprint,
            true);
        try {
            byte[] bytes = row
                .catalogContent()
                .getBytes(StandardCharsets.UTF_8);
            if (bytes.length > NetworkCatalogFiles.LIMIT ||
                !hash(bytes).equals(row.catalogDigest())) throw invalid();
            Snapshot value = JSON.readValue(bytes, Snapshot.class);
            if (value == null ||
                value.revision() != row.catalogRevision() ||
                !value.managed() ||
                value.repositories() == null) throw invalid();
            if (!fingerprint.equals(value.catalog())) {
                // 仅旧协议需要按部署项重建。新版由管理员完整管理，部署变更只要求重新核对。
                String draft = hash((fingerprint + row.catalogDigest()).getBytes(StandardCharsets.UTF_8));
                Snapshot review =
                    value.format() == null
                        ? new Snapshot(value.revision(),
                              true,
                              fingerprint,
                              mergeDefaults(value.repositories()),
                              null)
                        : value;
                return view(review, draft, false);
            }
            return view(value, row.catalogDigest(), true);
        } catch (IOException | ResourceFetchException error) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CATALOG_STORAGE);
        }
    }

    View prepare(DependencySourcesDo row, View old, DependencyCatalog input) {
        if (!files.enabled()) throw new BuildException(BuildErrorCode.NETWORK_CATALOG_DISABLED);
        if (input.revision() != row.catalogRevision() ||
            input.policyRevision() != row.revision() ||
            !old.digest().equals(input.catalog())) throw stale();
        if (!input.managed() || input.format() != FORMAT) throw invalid();
        return view(new Snapshot(input.revision() + 1,
                true,
                fingerprint,
                input.repositories(),
                FORMAT),
            fingerprint,
            true);
    }

    String save(View next, String actor) {
        try {
            byte[] data = JSON.writeValueAsBytes(new Snapshot(next.revision(),
                    true,
                    fingerprint,
                    next.entries(),
                    FORMAT));
            if (data.length > NetworkCatalogFiles.LIMIT) throw invalid();
            String digest = hash(data);
            if (storage.saveCatalog(next.revision() - 1,
                    digest,
                    new String(data, StandardCharsets.UTF_8),
                    actor,
                    System.currentTimeMillis()) != 1) throw stale();
            publish(digest, data);
            return digest;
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

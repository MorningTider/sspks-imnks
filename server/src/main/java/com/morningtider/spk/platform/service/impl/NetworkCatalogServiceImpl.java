package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.entity.ToolchainMirrorDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Gateway;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import com.morningtider.spk.platform.dto.ServicePolicy;
import com.morningtider.spk.platform.entity.NetworkCatalogDo;
import com.morningtider.spk.platform.mapper.AutomationSettingsMapper;
import com.morningtider.spk.platform.mapper.DependencySourcesMapper;
import com.morningtider.spk.platform.mapper.NetworkCatalogMapper;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 数据库是授权真源。Worker 只能按租约中的摘要定位同一份不可变文件。
 */
@Service
@DependsOnDatabaseInitialization
public class NetworkCatalogServiceImpl implements NetworkCatalogService {

    @Resource
    private NetworkCatalogMapper storage;

    @Resource
    private NetworkCatalogFiles files;

    @Resource
    private ObjectProvider<DeploymentProxies> deployment;

    @Resource
    private AutomationSettingsMapper automation;

    @Resource
    private DependencySourcesMapper dependencies;

    @Resource
    private ToolchainOriginMapper origins;

    @Resource
    private ObjectMapper json;

    @Value("${SPK_TOOLCHAIN_DEFAULT_SOURCE:}")
    private String defaultMirror;

    @PostConstruct
    void restore() {
        NetworkCatalogDo row = storage.current();
        if (row != null) {
            decode(row);
            files.publish(row.digest(),
                row.content().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private NetworkCatalog decode(NetworkCatalogDo row) {
        try {
            if (!hash(row.content().getBytes(StandardCharsets.UTF_8)).equals(row.digest())) throw storageError();
            NetworkCatalog value = json.readValue(row.content(),
                NetworkCatalog.class);
            if (value == null || value.revision() != row.revision()) throw storageError();
            NetworkCatalogPolicy.validate(value);
            return value;
        } catch (JsonProcessingException failure) {
            throw storageError();
        }
    }

    @Override
    public NetworkCatalog current() {
        NetworkCatalogDo row = storage.current();
        return row == null ? null : decode(row);
    }

    @Override
    public String digest() {
        NetworkCatalogDo row = storage.current();
        if (row == null) return null;
        if (!hash(row.content().getBytes(StandardCharsets.UTF_8)).equals(row.digest())) throw storageError();
        return row.digest();
    }

    @Override
    public NetworkCatalog read() {
        NetworkCatalog current = current();
        return current != null
            ? current
            : deployment.getObject().initialCatalog(files.enabled());
    }

    @Override
    @Transactional
    public NetworkCatalog save(NetworkCatalog input, String actor) {
        if (!files.enabled()) throw new BuildException(BuildErrorCode.NETWORK_CATALOG_DISABLED);
        NetworkCatalogPolicy.validate(input);
        if (storage.lock(input.revision()) != 1) throw stale();
        NetworkCatalog old = read();
        try {
            checkReferences(old, input);
            NetworkCatalog next = new NetworkCatalog(old.revision() + 1,
                true,
                List.copyOf(input.registries()),
                List.copyOf(input.mirrors()),
                List.copyOf(input.proxies()));
            String content = json.writeValueAsString(next);
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > NetworkCatalogFiles.LIMIT) throw new BuildException(BuildErrorCode.NETWORK_CATALOG_INVALID);
            String digest = hash(bytes);
            NetworkCatalogDo row = new NetworkCatalogDo(next.revision(),
                digest,
                content);
            if (storage.save(row, actor, System.currentTimeMillis()) != 1) throw stale();
            // 同步失败回滚数据库。保留旧文件，已发出的租约仍使用原授权。
            files.publish(digest, bytes);
            return next;
        } catch (JsonProcessingException failure) {
            throw storageError();
        }
    }

    private void checkReferences(NetworkCatalog old,
        NetworkCatalog next) throws JsonProcessingException {
        String current = automation.current();
        ServicePolicy services =
            current == null
                ? ServicePolicy.defaults()
                : json.readValue(current, AutomationSettings.class).services();
        Set<String> used = new HashSet<>();
        used.add(services.gitProxy());
        used.add(services.githubProxy());
        used.addAll(services.githubFallbackProxies());
        used.add(services.toolchainProxy());
        used.add(services.dependencyProxy());
        used.add(services.externalProxy());
        List<Group> groups = json.readValue(dependencies.current().groupsJson(),
            new TypeReference<>() {});
        for (Group group : groups) {
            for (Route route : group.routes()) used.add(route.proxy());
        }
        for (Gateway proxy : old.proxies()) {
            if (used.contains(proxy.id()) && !next.proxies().contains(proxy)) throw inUse();
        }
        Set<String> active = new HashSet<>();
        active.add(services.imageMirror());
        String selected = Objects.requireNonNullElse(origins.selected(),
            defaultMirror);
        if (!selected.startsWith("@")) active.add(selected);
        Set<String> protectedSites = new HashSet<>(active);
        for (Mirror site : old.mirrors()) {
            if (!active.contains(site.id())) continue;
            Mirror after = find(next, site.id());
            if (after == null) throw inUse();
            for (String alternate : site.fallbacks()) {
                if (after.fallbacks().contains(alternate)) protectedSites.add(alternate);
            }
        }
        for (Mirror site : old.mirrors()) {
            if (!protectedSites.contains(site.id())) continue;
            Mirror after = find(next, site.id());
            if (after == null ||
                !site.host().equals(after.host()) ||
                !Objects.equals(site.authHost(), after.authHost()) ||
                !Objects.equals(site.cdnHost(), after.cdnHost())) throw inUse();
        }
        for (ToolchainMirrorDo entry : origins.entries()) {
            if (find(old, entry.id()) == null && find(next, entry.id()) != null) throw inUse();
        }
    }

    private static Mirror find(NetworkCatalog catalog, String id) {
        return catalog
            .mirrors()
            .stream()
            .filter(site -> site.id().equals(id))
            .findFirst()
            .orElse(null);
    }

    private static BuildException storageError() {
        return new BuildException(BuildErrorCode.NETWORK_CATALOG_STORAGE);
    }

    private static BuildException stale() {
        return new BuildException(BuildErrorCode.NETWORK_CATALOG_STALE);
    }

    private static BuildException inUse() {
        return new BuildException(BuildErrorCode.NETWORK_CATALOG_IN_USE);
    }
}

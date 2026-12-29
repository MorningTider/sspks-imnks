package com.morningtider.spk.build.toolchain;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.entity.ToolchainCacheDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.ToolchainCacheMapper;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Query;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.platform.OperationFixtures;
import com.morningtider.spk.platform.dto.OperationsPolicy;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在真实 SQLite 上核验缓存隔离和离线策略。外部目录按协议返回合成数据。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-tool-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.connection-timeout=1500",
        "SPK_TOOLCHAIN_MIRRORS=",
        "SPK_TOOLCHAIN_HTTPS_PROXY=",
    })
@Transactional
class ToolchainCacheTest {

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("test.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSession session;

    @Resource
    private ToolchainCacheMapper records;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private ToolchainOriginMapper choices;

    @Resource
    private MirrorCatalog mirrors;

    @Resource
    private TrustedToolImages deployed;

    private final BuildImageService registries = mock(BuildImageService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final Query go = new Query("go", "linux/amd64", List.of());
    private final PlatformSettingsService settings = OperationFixtures.settings(1024L * 1024);
    private final ToolchainCatalog catalog = new ToolchainCatalog();
    private final ToolchainCache cache = new ToolchainCache();
    private final ToolchainCacheSync sync = new ToolchainCacheSync();
    private int requests;
    private int failure;
    private String origin = "hub.docker.com";
    private Proxy proxy = Proxy.NO_PROXY;
    private Runnable afterRead = () -> {};

    private final TrustedToolImages images = new TrustedToolImages() {
        @Override
        String routeName() {
            return "direct";
        }

        @Override
        Access access(String template) {
            return new Access(origin, routeName(), proxy);
        }

        @Override
        JsonNode fetch(String endpoint) {
            requests++;
            afterRead.run();
            if (failure == -1) throw new BuildException(BuildErrorCode.TOOLCHAIN_TLS);
            if (failure != 0) throw rejected(failure);
            String version = endpoint.contains("golang") ? "1.25.2" : "3.12.1";
            return json.valueToTree(Map.of("results",
                    List.of(Map.of("name",
                            version,
                            "images",
                            List.of(Map.of("os",
                                    "linux",
                                    "architecture",
                                    "amd64",
                                    "digest",
                                    "sha256:" + "b".repeat(64)),
                                Map.of("os",
                                    "linux",
                                    "architecture",
                                    "arm64",
                                    "digest",
                                    "sha256:" + "c".repeat(64)))))));
        }
    };

    @BeforeEach
    void configure() {
        when(registries.registries()).thenReturn(Set.of("docker.io"));
        ReflectionTestUtils.setField(catalog, "settings", settings);
        ReflectionTestUtils.setField(catalog, "registries", registries);
        ReflectionTestUtils.setField(catalog, "pipelines", pipelines);
        ReflectionTestUtils.setField(catalog, "images", images);
        ReflectionTestUtils.setField(sync, "cache", cache);
        ReflectionTestUtils.setField(sync, "catalog", catalog);
        install(cache);
    }

    private void install(ToolchainCache target) {
        ReflectionTestUtils.setField(target, "records", records);
        ReflectionTestUtils.setField(target, "images", images);
        ReflectionTestUtils.setField(target, "json", json);
        ReflectionTestUtils.setField(target, "settings", settings);
        ReflectionTestUtils.setField(catalog, "cache", target);
    }

    @Test
    void persistsOnlyVerifiedResultsWithoutEvidenceAndRechecksAccess() {
        Query python = new Query("python",
            "linux/arm64",
            List.of(new ToolRequirement("python",
                    "3.12.*",
                    "temporary/service-A/pyproject.toml")));
        Resolution first = catalog.resolve(python);
        assertEquals("LIVE", first.cache().state());
        assertTrue(first.image().endsWith("c".repeat(64)));
        install(new ToolchainCache());
        Query same = new Query("python",
            "linux/arm64",
            List.of(new ToolRequirement("python", "3.12.*", "service-B")));
        assertEquals("FRESH", catalog.options(same).cache().state());
        assertEquals(1, requests);
        Resolution copy = catalog.resolve(same);
        assertEquals("FRESH", copy.cache().state());
        assertEquals(first.lock(), copy.lock());
        assertFalse(records.all().getFirst().requirements().contains("temporary"));
        assertEquals(1, requests);
        assertEquals("LIVE",
            catalog
                .resolve(new Query("python", "linux/amd64", same.tools()))
                .cache()
                .state());
        assertEquals("LIVE", catalog.resolve(go).cache().state());
        assertEquals(3, requests);
        when(registries.registries()).thenReturn(Set.of("mcr.microsoft.com"));
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        assertEquals(0, sync.status().entries());
    }

    @Test
    void changingActualProxyAndRegistryPartitionsResults() {
        catalog.resolve(go);
        proxy = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("proxy.invalid", 3128));
        assertEquals(0, sync.status().entries());
        catalog.resolve(go);
        origin = "approved-mirror";
        catalog.resolve(go);
        assertEquals(3, requests);
        afterRead = () -> origin = "changed-in-flight";
        assertEquals(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED.getCode(),
            assertThrows(BuildException.class, () ->
                catalog.resolve(go, true)).getErrorCode());
        assertEquals(0, sync.status().entries());
    }

    @Test
    void revokedMirrorKeepsRecoveryControlsAvailableButRejectsLookups() {
        catalog.resolve(go);
        ReflectionTestUtils.setField(cache, "images", deployed);
        choices.choose("withdrawn", "admin", System.currentTimeMillis());
        assertEquals(0, sync.status().entries());
        assertEquals("withdrawn", mirrors.options().selected());
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        mirrors.probe(new MirrorCatalog.Probe("@official", null, null),
            deployed,
            "admin");
        assertEquals(1, sync.status().fresh());
        assertEquals(1, requests);
    }

    @Test
    void onlyTransientFailureAllowsBoundedStaleWithoutRenewal() {
        catalog.resolve(go);
        age(1);
        failure = 504;
        Resolution offline = catalog.resolve(go);
        assertEquals("STALE", offline.cache().state());
        assertEquals(3, requests);
        assertTrue(offline.cache().warning().contains("超时"));
        assertThrows(BuildException.class, () -> catalog.resolve(go, true));
        assertEquals(offline.cache().verifiedAt(),
            records.all().getFirst().verifiedAt());
        OperationsPolicy baseline = settings.operationLimits();
        when(settings.operations()).thenReturn(new OperationsPolicy(null,
                0,
                null,
                null,
                null,
                null,
                null,
                null).effective(baseline));
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        age(25);
        when(settings.operations()).thenReturn(baseline);
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        failure = 0;
        sync.synchronize(false);
        assertEquals(1, sync.status().fresh());
        assertEquals(0, sync.status().lastFailures());
    }

    @ParameterizedTest
    @ValueSource(ints = { 301, 401, 403, 407, 404, -1 })
    void authenticationCertificatesRedirectsAndInvalidDataFailClosed(int status) {
        catalog.resolve(go);
        age(1);
        failure = status;
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        assertEquals(2, requests);
        assertEquals(0, sync.status().entries());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failedSchedulingTransactionCannotRestoreRevokedRowWithOneConnection() {
        catalog.resolve(go);
        age(1);
        failure = -1;
        assertEquals(BuildErrorCode.TOOLCHAIN_TLS.getCode(),
            assertThrows(BuildException.class, () ->
                transactions.executeWithoutResult(status -> {
                    db.update("UPDATE spk_toolchain_cache SET tag=tag");
                    catalog.resolve(go);
                })).getErrorCode());
        failure = 504;
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        await()
            .atMost(3, TimeUnit.SECONDS)
            .until(() -> records.all().isEmpty());
        install(new ToolchainCache());
        assertThrows(BuildException.class, () -> catalog.resolve(go));
    }

    @Test
    void delayedDeletionPreservesReplacementVerifiedInSameMillisecond() {
        catalog.resolve(go);
        ToolchainCacheDo row = records.all().getFirst();
        ToolchainCacheDo newer = new ToolchainCacheDo(row.scope(),
            row.requirements(),
            row.image().replace("b".repeat(64), "a".repeat(64)),
            row.toolchainLock(),
            row.tag(),
            row.verifiedAt());
        records.save(newer);
        records.invalidate(row);
        assertEquals(List.of(newer), records.all());
    }

    @Test
    void invalidationDuringNetworkFailureDoesNotReviveOldData() {
        catalog.resolve(go);
        age(1);
        ToolchainCacheDo row = records.all().getFirst();
        failure = 504;
        afterRead = () -> records.invalidate(row);
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        assertTrue(records.all().isEmpty());
    }

    @Test
    void syncDoesNotChangeLocksAndMalformedDigestCannotBeReused() {
        catalog.resolve(go);
        sync.synchronize(false);
        assertEquals(1, requests);
        sync.synchronize(true);
        assertEquals(2, requests);
        assertTrue(pipelines.recentToolchains().isEmpty());
        db.update("UPDATE spk_toolchain_cache SET image='untrusted'");
        failure = 429;
        assertThrows(BuildException.class, () -> catalog.resolve(go));
        assertEquals(3, requests);
        assertNull(sync.status().lastVerifiedAt());
    }

    @Test
    void boundsPersistenceAndDoesNotRevokeNewerRecords() {
        catalog.resolve(go);
        ToolchainCacheDo row = records.all().getFirst();
        for (int i = 1; i < 132; i++) {
            records.save(new ToolchainCacheDo("other" + i,
                    row.requirements(),
                    row.image(),
                    row.toolchainLock(),
                    row.tag(),
                    row.verifiedAt() - i));
        }
        records.trim();
        assertEquals(128, records.all().size());
        age(2);
        records.invalidate(row);
        assertEquals(128, records.all().size());
    }

    private void age(int hours) {
        db.update("UPDATE spk_toolchain_cache SET verified_at = ?",
            System.currentTimeMillis() - TimeUnit.HOURS.toMillis(hours));
        session.clearCache();
    }
}

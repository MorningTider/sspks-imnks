package com.morningtider.spk.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.NetworkCatalog;
import com.morningtider.spk.platform.dto.NetworkCatalog.Gateway;
import com.morningtider.spk.platform.dto.NetworkCatalog.Mirror;
import com.morningtider.spk.platform.service.NetworkCatalogService;
import jakarta.annotation.Resource;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 独立 SQLite 和私有目录验证管理员授权、并发提交与发布失败回滚。
 */
@SpringBootTest(properties = {
        "platform.admin-password=test-network",
        "platform.repository-base-url=https://repository.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_BUILD_IMAGE_REGISTRIES=docker.io",
        "SPK_TOOLCHAIN_MIRRORS=primary=https://one.example.org",
        "SPK_TOOLCHAIN_DEFAULT_SOURCE=primary",
        "SPK_APPROVED_PROXIES=edge=http://localhost:8123",
    })
@AutoConfigureMockMvc
class NetworkCatalogTest {

    private static final String API =
        "/api/admin/platform/settings/network/catalog";
    private static final List<String> REGISTRIES = List.of("docker.io",
        "private.example.org:8443");
    private static final List<Gateway> PROXIES = List.of(new Gateway("edge", "http://localhost:8123"));
    private static final Mirror FIRST = new Mirror("primary",
        "one.example.org",
        null,
        null,
        List.of("two", "three"));
    private static final Mirror SECOND = new Mirror("two",
        "two.example.org",
        "auth.example.org",
        "cdn.example.org",
        List.of("primary"));
    private static final Mirror THIRD = new Mirror("three",
        "three.example.org",
        null,
        null,
        List.of());
    private static final List<Mirror> MIRRORS = List.of(FIRST, SECOND, THIRD);
    private static final NetworkCatalog REQUEST = new NetworkCatalog(0,
        true,
        REGISTRIES,
        MIRRORS,
        PROXIES);

    @TempDir
    static Path home;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + home.resolve("network.db"));
        values.add("platform.storage", () ->
            home.resolve("packages").toString());
        values.add("SPK_NETWORK_CATALOG_DIR", () ->
            home.resolve("private").toString());
    }

    @Resource
    private NetworkCatalogService service;

    @Resource
    private NetworkCatalogFiles files;

    @Resource
    private DeploymentProxies deployed;

    @Resource
    private NetworkRoutes routes;

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ObjectMapper json;

    @BeforeEach
    void resetSnapshot() {
        jdbc.update("UPDATE platform_network_catalog SET revision=0, digest='', content='' WHERE id=1");
    }

    @Test
    @WithMockUser(roles = "USER")
    void rejectsOrdinaryUsers() throws Exception {
        mvc.perform(get(API)).andExpect(status().isForbidden());
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(REQUEST))).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void savesPrivateImmutableSnapshotAndCanRebuildItFromTheDatabase() throws Exception {
        assertNull(service.current());
        assertNull(service.digest());
        mvc.perform(get(API))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(0))
            .andExpect(jsonPath("$.data.managed").value(true))
            .andExpect(jsonPath("$.data.proxies[0].id").value("edge"));
        byte[] input = json.writeValueAsBytes(REQUEST);
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(input))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1))
            .andExpect(jsonPath("$.data.mirrors[0].fallbacks[1]").value("three"));
        NetworkCatalog current = service.current();
        assertEquals(current, service.read());
        assertEquals("three.example.org", deployed.mirror("three"));
        assertEquals(REGISTRIES, deployed.registries());
        String hash = service.digest();
        Path dir = home.resolve("private");
        Path copy = dir.resolve(hash + ".json");
        assertEquals("rwx------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)));
        assertEquals("rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)));
        byte[] body = Files.readAllBytes(copy);
        assertEquals(hash,
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        assertEquals(current, json.readValue(body, NetworkCatalog.class));
        mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(input))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0040162"));
        Files.move(copy,
            Files.createTempDirectory(home, "offline").resolve("backup.json"));
        ReflectionTestUtils.invokeMethod(service, "restore");
        assertTrue(Files.exists(copy));
        NetworkCatalog newer = service.save(new NetworkCatalog(1, true, REGISTRIES, MIRRORS, List.of()),
            "admin");
        assertEquals(2, newer.revision());
        assertTrue(deployed.names().isEmpty());
        assertTrue(Files.exists(copy));
        assertFalse(hash.equals(service.digest()));
    }

    @Test
    void storageFailureRollsBackThePendingRevision(@TempDir Path test) throws Exception {
        NetworkCatalog previous = service.save(REQUEST, "admin");
        String digest = service.digest();
        Path destination = Files.createSymbolicLink(test.resolve("link"),
            home.resolve("private"));
        String normal = home.resolve("private").toString();
        try {
            ReflectionTestUtils.setField(files,
                "directory",
                destination.toString());
            expect(previous, BuildErrorCode.NETWORK_CATALOG_STORAGE);
            assertEquals(previous, service.current());
            assertEquals(digest, service.digest());
            ReflectionTestUtils.setField(files, "directory", "");
            expect(previous, BuildErrorCode.NETWORK_CATALOG_DISABLED);
        } finally {
            ReflectionTestUtils.setField(files, "directory", normal);
        }
    }

    private void expect(NetworkCatalog input, BuildErrorCode error) {
        BuildException failure = assertThrows(BuildException.class, () ->
            service.save(input, "admin"));
        assertEquals(error.getCode(), failure.getErrorCode());
    }

    @Test
    @Transactional
    void refusesToRebindCurrentSourceDependencyOrServiceIds() {
        expect(new NetworkCatalog(0, true, REGISTRIES, List.of(), PROXIES),
            BuildErrorCode.NETWORK_CATALOG_IN_USE);
        jdbc.update("UPDATE spk_dependency_sources SET groups_json=? WHERE id=1",
            "[{\"ecosystem\":\"npm\",\"routes\":[{\"source\":\"@official\",\"proxy\":\"edge\"}]}]");
        expect(new NetworkCatalog(0, true, REGISTRIES, MIRRORS, List.of()),
            BuildErrorCode.NETWORK_CATALOG_IN_USE);
        jdbc.update("UPDATE spk_dependency_sources SET groups_json='[]' WHERE id=1");
        jdbc.update("INSERT OR REPLACE INTO platform_automation_settings(id,settings) VALUES(1,?)",
            "{\"services\":{\"gitProxy\":\"edge\"}}");
        expect(new NetworkCatalog(0,
                true,
                REGISTRIES,
                MIRRORS,
                List.of(new Gateway("edge", "http://127.0.0.1:8080"))),
            BuildErrorCode.NETWORK_CATALOG_IN_USE);
        jdbc.update("INSERT INTO spk_toolchain_mirrors VALUES('three','old.example.org',NULL,1,'test',1)");
        expect(REQUEST, BuildErrorCode.NETWORK_CATALOG_IN_USE);
    }

    private static final String SETTINGS =
        "/api/admin/platform/settings/automation";

    private ObjectNode currentAutomation() throws Exception {
        byte[] body = mvc
            .perform(get(SETTINGS))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        return (ObjectNode) json.readTree(body).path("data");
    }

    @Test
    @Transactional
    @WithMockUser(roles = "ADMIN")
    void githubSettingsKeepOldClientsAndReserveEverySelectedGateway() throws Exception {
        ObjectNode draft = currentAutomation();
        ObjectNode policy = (ObjectNode) draft.path("services");
        assertEquals(45, policy.path("githubTimeoutSeconds").asInt());
        assertEquals(45, routes.githubTimeoutSeconds());
        assertTrue(policy.path("githubFallbackProxies").isArray());
        assertTrue(policy.path("githubFallbackProxies").isEmpty());
        policy.put("githubTimeoutSeconds", 90);
        policy.putArray("githubFallbackProxies").add("edge");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(draft))).andExpect(status().isOk());
        ObjectNode legacy = currentAutomation();
        ObjectNode oldPolicy = (ObjectNode) legacy.path("services");
        oldPolicy.remove(List.of("githubTimeoutSeconds", "githubFallbackProxies"));
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(legacy))).andExpect(status().isOk());
        mvc.perform(get(SETTINGS))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.services.githubTimeoutSeconds").value(90))
            .andExpect(jsonPath("$.data.services.githubFallbackProxies[0]").value("edge"));
        expect(new NetworkCatalog(0, true, REGISTRIES, MIRRORS, List.of()),
            BuildErrorCode.NETWORK_CATALOG_IN_USE);
        expect(new NetworkCatalog(0,
                true,
                REGISTRIES,
                MIRRORS,
                List.of(new Gateway("edge", "http://localhost:8200"))),
            BuildErrorCode.NETWORK_CATALOG_IN_USE);
        ObjectNode clear = currentAutomation();
        ((ObjectNode) clear.path("services")).putArray("githubFallbackProxies");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(clear))).andExpect(status().isOk());
        assertTrue(service
                .save(new NetworkCatalog(0, true, REGISTRIES, MIRRORS, List.of()),
                    "admin")
                .proxies()
                .isEmpty());
    }

    @Test
    @Transactional
    @WithMockUser(roles = "ADMIN")
    void githubRuntimeUsesOnlyApprovedAddressesInCurrentOrder() throws Exception {
        service.save(new NetworkCatalog(0,
                true,
                REGISTRIES,
                MIRRORS,
                List.of(PROXIES.getFirst(),
                    new Gateway("secondary", "http://localhost:8102"),
                    new Gateway("last", "http://localhost:8103"),
                    new Gateway("alias", "http://localhost:8123"))),
            "admin");
        ObjectNode draft = currentAutomation();
        ObjectNode policy = (ObjectNode) draft.path("services");
        policy.put("githubProxy", "edge");
        policy.put("githubTimeoutSeconds", 180);
        policy.putArray("githubFallbackProxies").add("alias");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(draft))).andExpect(status().isBadRequest());
        policy.putArray("githubFallbackProxies").add("last").add("secondary");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(draft))).andExpect(status().isOk());
        assertEquals(180, routes.githubTimeoutSeconds());
        assertEquals(List.of(routes.github(),
                deployed.resolve("last", null),
                deployed.resolve("secondary", null)),
            routes.githubRoutes());
        ObjectNode next = currentAutomation();
        ObjectNode changed = (ObjectNode) next.path("services");
        changed.put("githubTimeoutSeconds", 5);
        changed.put("githubProxy", "@direct");
        changed.putArray("githubFallbackProxies").add("edge");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(next))).andExpect(status().isOk());
        assertEquals(5, routes.githubTimeoutSeconds());
        assertEquals(List.of(Proxy.NO_PROXY, deployed.resolve("edge", null)),
            routes.githubRoutes());
    }

    @Test
    @Transactional
    @WithMockUser(roles = "ADMIN")
    void githubLimitsAndAuthorizationRejectTheWholeDraft() throws Exception {
        ObjectNode current = currentAutomation();
        ObjectNode draft = current.deepCopy();
        ObjectNode policy = (ObjectNode) draft.path("services");
        for (String raw : List.of("4", "181", "30.5", "\"60\"")) {
            policy.set("githubTimeoutSeconds", json.readTree(raw));
            mvc.perform(put(SETTINGS)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(draft))).andExpect(status().isBadRequest());
        }
        policy.put("githubTimeoutSeconds", 5);
        for (List<String> ids : List.of(List.of("@direct"),
            List.of("missing"),
            List.of("http://localhost:8123"),
            List.of("edge", "edge"),
            List.of("edge", "two", "three", "four", "five", "six"))) {
            policy.set("githubFallbackProxies", json.valueToTree(ids));
            mvc.perform(put(SETTINGS)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(draft))).andExpect(status().isBadRequest());
        }
        for (String raw : List.of("[false]", "[null]", "[123]")) {
            policy.set("githubFallbackProxies", json.readTree(raw));
            mvc.perform(put(SETTINGS)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(draft))).andExpect(status().isBadRequest());
        }
        policy.put("githubProxy", "edge");
        policy.putArray("githubFallbackProxies").add("edge");
        mvc.perform(put(SETTINGS)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(draft))).andExpect(status().isBadRequest());
        assertEquals(current, currentAutomation());
    }

    @Test
    void validatesAddressesAndOnlyAllowsExplicitUniqueFallbacks() {
        for (String value : List.of("https://host.test:8080",
            "http://user:pass@host.test:8080",
            "http://host.test:0",
            "http://001.2.3.4:80",
            "http://123:80",
            "http://[::ffff:127.0.0.1]:80",
            "http://host.test:70000",
            "http://host.test:1234/path",
            "http://host.test:1234?param")) {
            expect(new NetworkCatalog(0,
                    true,
                    REGISTRIES,
                    MIRRORS,
                    List.of(new Gateway("test", value))),
                BuildErrorCode.NETWORK_CATALOG_INVALID);
        }
        for (List<String> backups : List.of(List.of("primary"),
            List.of("other"),
            List.of("two", "two"),
            List.of("1", "2", "3", "4", "5", "6", "7", "8", "9"))) {
            Mirror site = new Mirror("primary",
                "one.example.org",
                null,
                null,
                backups);
            expect(new NetworkCatalog(0,
                    true,
                    REGISTRIES,
                    List.of(site, SECOND),
                    PROXIES),
                BuildErrorCode.NETWORK_CATALOG_INVALID);
        }
        for (String invalid : List.of("http://bad.test",
            "BAD.test",
            "bad.local",
            "192.168.0.1",
            "host:8080",
            "x.test:0",
            "x.test:65536")) {
            expect(new NetworkCatalog(0, true, List.of(invalid), MIRRORS, PROXIES),
                BuildErrorCode.NETWORK_CATALOG_INVALID);
        }
        expect(new NetworkCatalog(0, true, List.of(), MIRRORS, PROXIES),
            BuildErrorCode.NETWORK_CATALOG_INVALID);
        assertNull(service.digest());
    }

    @Test
    void rejectsUnsafeWorkerCopies(@TempDir Path test) throws Exception {
        NetworkCatalogFiles isolated = new NetworkCatalogFiles();
        Path dir = test.resolve("private");
        ReflectionTestUtils.setField(isolated, "directory", dir.toString());
        byte[] content = json.writeValueAsBytes(REQUEST);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        isolated.publish(digest, content);
        Path target = dir.resolve(digest + ".json");
        Files.createLink(test.resolve("copy"), target);
        assertThrows(BuildException.class, () ->
            isolated.publish(digest, content));
        String link = "c".repeat(64);
        Files.createSymbolicLink(dir.resolve(link + ".json"), target);
        assertThrows(BuildException.class, () ->
            isolated.publish(link, content));
        assertThrows(BuildException.class, () ->
            isolated.publish("d".repeat(64), new byte[65537]));
    }

    @Test
    void competingSavesPublishExactlyOneRevision() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> action = () -> {
            start.await();
            try {
                return String.valueOf(service.save(REQUEST, "admin").revision());
            } catch (BuildException conflict) {
                return conflict.getErrorCode();
            }
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> first = pool.submit(action);
            Future<String> second = pool.submit(action);
            start.countDown();
            assertEquals(List.of("0040162", "1"),
                List.of(first.get(), second.get()).stream().sorted().toList());
            assertEquals(1, service.current().revision());
        }
    }
}

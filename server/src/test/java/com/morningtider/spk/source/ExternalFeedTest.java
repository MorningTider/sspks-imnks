package com.morningtider.spk.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalFeedDto;
import com.morningtider.spk.source.dto.ExternalFeedResultDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.dto.FeedAdapterDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.ExternalFeedService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.source.service.impl.ExternalCatalogServiceImpl;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 以真实管理端和 DSM 接口验证聚合，远程访问只读取受控的目录样本。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-test-password",
        "platform.repository-base-url=https://spk.example",
        "platform.private-package-ids=hidden",
        "platform.upstream.check-cron=-",
        "SPK_EXTERNAL_CATALOG_HOSTS=one.example,two.example:8880",
        "SPK_EXTERNAL_SOURCE_MASTER_KEY=cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
        "platform.feed-timeout-ms=500",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class ExternalFeedTest {

    private static final String FIRMWARE = "7.4-90080";
    private static final String ONE = "https://one.example/";
    private static final String TWO = "https://two.example:8880/";
    private static final String ERP = """
    {"package":"jshERP","version":"3.3","dname":"华夏ERP","maintainer":"季圣华",
     "distributor":"裙下孤魂","maintainer_url":"https://developer.example/",
     "distributor_url":"https://two.example:8880/","download_count":17179,
     "desc":"华夏ERP 原始介绍","changelog":"首个套件版本。","size":"9012",
     "checksum":"abcd1234abcd1234abcd1234abcd1234",
     "thumbnail":["https://two.example:8880/32.png","https://two.example:8880/72.png"],
     "link":"https://two.example:8880/?redirect=jshERP-3.3.spk",
     "other":{"chs":"中文","flag":true,"tags":[1,"two"]}}
    """;

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void configureStorage(DynamicPropertyRegistry registry) {
        registry.add("platform.upstream.workflow-runner.enabled", () -> false);
        registry.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + directory.resolve("test.db"));
        registry.add("platform.storage", () ->
            directory.resolve("artifacts").toString());
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            directory.resolve("dependencies").toString());
        registry.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            directory.resolve("images").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ExternalSourceConfigService sources;

    @Resource
    private ExternalFeedService feeds;

    @Resource
    private ExternalCatalogServiceImpl catalogs;

    @Resource
    private ObjectMapper json;

    @Resource
    private JdbcTemplate database;

    private Object client;
    private final AtomicInteger calls = new AtomicInteger();
    private final Map<String, Supplier<String>> responses =
        new ConcurrentHashMap<>();
    private volatile URI lastRequest;

    @BeforeEach
    void interceptDirectories() {
        client = ReflectionTestUtils.getField(catalogs,
            "externalCatalogClient");
        ExternalCatalogClient fake = new ExternalCatalogClient() {
            @Override
            public byte[] fetch(URI uri) {
                validateCatalogUri(uri);
                lastRequest = uri;
                calls.incrementAndGet();
                return ("{\"packages\":[" +
                    responses.get(uri.getHost()).get() +
                    "]}").getBytes(StandardCharsets.UTF_8);
            }
        };
        ReflectionTestUtils.setField(fake,
            "configuredHosts",
            "one.example,two.example:8880");
        ReflectionTestUtils.setField(catalogs, "externalCatalogClient", fake);
    }

    @AfterEach
    void restoreDirectories() {
        ReflectionTestUtils.setField(catalogs, "externalCatalogClient", client);
    }

    @Test
    void persistsSourceModelAndDerivesDefaultMatrixWithoutOverwritingOnOldClients() {
        String model = "synology_x86_64_sample+";
        String id = sources
            .save(null,
                new ExternalSourceConfigDto(null,
                    "设备目标",
                    ONE,
                    FIRMWARE,
                    model),
                null)
            .id();
        assertEquals(model, sources.loadMatrix(id).getFirst().unique());
        assertEquals("x86_64", sources.loadMatrix(id).getFirst().arch());
        assertEquals(model,
            sources.page(1, 10, "设备目标", "").items().getFirst().model());
        sources.save(id,
            new ExternalSourceConfigDto(id, "改名", ONE, FIRMWARE),
            null);
        assertEquals(model, sources.loadMatrix(id).getFirst().unique());
        assertEquals(0, calls.get());
    }

    private String source(String url) {
        return sources
            .save(null,
                new ExternalSourceConfigDto(null, "工作台别名", url, FIRMWARE),
                null)
            .id();
    }

    private ExternalFeedDto rule(String id, int priority) {
        return new ExternalFeedDto(true,
            priority,
            List.of(),
            List.of(),
            true,
            feeds.settings(id).revision(),
            null);
    }

    private JsonNode catalog() throws Exception {
        return json
            .readTree(mvc
                    .perform(get("/repository")
                            .param("unique", "synology_geminilake_920+")
                            .param("arch", "geminilake")
                            .param("major", "7")
                            .param("minor", "4")
                            .param("build", "90080")
                            .param("language", "cht"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("packages");
    }

    @Test
    void keepsOriginalPresentationAndDirectLinkOnEveryRefresh() throws Exception {
        String id = source(TWO);
        responses.put("two.example", () -> ERP);
        assertTrue(catalog().isEmpty());
        assertEquals(0, calls.get());
        Cookie csrf = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        MockHttpSession session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("username", "admin")
                    .param("password", "local-test-password"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        String base = "/api/admin/sources/feeds/";
        ObjectNode settings = (ObjectNode) json
            .readTree(mvc
                    .perform(get(base + id).session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.enabled").value(false))
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
        settings
            .put("enabled", true)
            .put("confirmed", true)
            .put("priority", 42);
        mvc.perform(put(base + id)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType("application/json")
                .content(json.writeValueAsBytes(settings)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(true));
        mvc.perform(get("/api/admin/sources/configurations/page").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].feedPriority").value(42));
        assertEquals(0, calls.get());
        JsonNode actual = catalog();
        assertEquals(1, actual.size());
        assertEquals(json.readTree(ERP), actual.get(0));
        assertTrue(lastRequest.getQuery().contains("language=cht"));
        assertTrue(lastRequest.getQuery().contains("build=90080"));
        responses.put("two.example", () -> ERP.replace("17179", "17180"));
        assertEquals(17180, catalog().get(0).get("download_count").asInt());
        assertEquals(2, calls.get());
        mvc.perform(post(base + "preview")
                .param("firmware", FIRMWARE)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.entries[0].sourceName").value("工作台别名"))
            .andExpect(jsonPath("$.data.entries[0].byline").value("季圣华"))
            .andExpect(jsonPath("$.data.entries[0].link").doesNotExist())
            .andExpect(jsonPath("$.data.sources[0].offered").value(1));
        assertEquals(0,
            database.queryForObject("SELECT count(*) FROM spk_artifacts",
                Integer.class));
        assertEquals(0,
            database.queryForObject("SELECT count(*) FROM spk_external_source_sync",
                Integer.class));
    }

    @Test
    void mergesByPriorityThenVersionWithoutOverridingManagedPackages() throws Exception {
        String one = source(ONE);
        String two = source(TWO);
        database.update("INSERT INTO spk_automatic_publication_holds VALUES ('held','admin','today')");
        String item = ERP.replace(TWO, ONE)
            .replace("3.3", "3.10")
            .replace("jshERP", "JSHERP")
            .replace("checksum", "md5");
        responses.put("one.example", () ->
            String.join(",",
                item,
                item.replace("JSHERP", "hidden"),
                item.replace("JSHERP", "HELD"),
                item.replace("JSHERP", "blocked"),
                item.replace("JSHERP", "ignored")));
        responses.put("two.example", () -> ERP);
        feeds.save(one, rule(one, 20), true);
        feeds.save(two, rule(two, 10), true);
        assertEquals("3.3", catalog().get(0).get("version").asText());
        feeds.save(one,
            new ExternalFeedDto(true,
                10,
                List.of("jsherp", "blocked", "hidden", "held"),
                List.of("Blocked"),
                false,
                feeds.settings(one).revision(),
                null),
            true);
        assertEquals(json.readTree("[" + item + "]"), catalog());
        assertTrue(feeds.resolve("7.3-90080", "chs").selections().isEmpty());
    }

    @Test
    void rejectsPrivateSourcesAndDoesNotReuseStaleApprovals() {
        assertThrows(ExternalSourceException.class, () ->
            source("https://one.example:8880/"));
        String id = source(ONE);
        ExternalFeedDto initial = rule(id, 10);
        assertThrows(ExternalSourceException.class, () ->
            feeds.save(id, initial, false));
        feeds.save(id, initial, true);
        assertThrows(ExternalSourceException.class, () ->
            feeds.save(id, initial, true));
        sources.save(id,
            new ExternalSourceConfigDto(id, "新地址", TWO, FIRMWARE),
            null);
        assertFalse(feeds.settings(id).enabled());
        assertThrows(ExternalSourceException.class, () ->
            feeds.save(id, initial, true));
        String withKey = source(ONE + "?key=private");
        assertThrows(ExternalSourceException.class, () ->
            feeds.save(withKey, rule(withKey, 10), true));
        sources.save(id,
            new ExternalSourceConfigDto(id, "需鉴权", TWO, FIRMWARE),
            "private");
        assertThrows(ExternalSourceException.class, () ->
            feeds.save(id, rule(id, 10), true));
        assertEquals(0, calls.get());
    }

    @Test
    void forwardsRealDeviceAndIsolatesFallbackByModel() throws Exception {
        String id = source(TWO);
        feeds.save(id, rule(id, 1), true);
        responses.put("two.example", () ->
            ERP.replace("\"other\":",
                "\"arch\":\"armv8\",\"model\":\"synology_rtd1619b_223\",\"other\":"));
        DsmTarget arm = DsmTarget.device("synology_rtd1619b_223", "rtd1619b");
        assertEquals(1,
            feeds.resolve(FIRMWARE, "cht", arm).selections().size());
        assertTrue(lastRequest.getQuery().contains("unique=synology_rtd1619b_223"));
        assertTrue(lastRequest.getQuery().contains("arch=rtd1619b"));
        responses.put("two.example", () -> {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
        });
        assertTrue(catalog().isEmpty());
        assertTrue(feeds
                .resolve(FIRMWARE,
                    "cht",
                    DsmTarget.device("synology_rtd1619b_423", "rtd1619b"))
                .selections()
                .isEmpty());
        assertEquals(1,
            feeds.resolve(FIRMWARE, "cht", arm).selections().size());
    }

    @Test
    void skipsUnsafeOrIncompatibleEntriesIndividually() throws Exception {
        String id = source(TWO);
        feeds.save(id, rule(id, 1), true);
        responses.put("two.example", () ->
            String.join(",",
                ERP,
                "null",
                "{}",
                ERP.replace("jshERP", "offsite").replace(TWO, ONE),
                ERP.replace("jshERP", "token").replace("?redirect=", "?token="),
                ERP.replace("jshERP", "private").replace("32.png",
                    "32.png?access_token=abc"),
                ERP.replace("jshERP", "broken").replace("9012", "-1"),
                ERP.replace("jshERP", "arm").replace("\"other\":",
                    "\"arch\":\"armada370\",\"other\":"),
                ERP.replace("jshERP", "beta").replace("\"other\":",
                    "\"beta\":true,\"other\":")));
        assertEquals(json.readTree("[" + ERP + "]"), catalog());
    }

    @Test
    void readsInParallelAndLimitsFallbackToSameLanguageAndSettings() throws Exception {
        String one = source(ONE);
        String two = source(TWO);
        feeds.save(one, rule(one, 10), true);
        feeds.save(two, rule(two, 10), true);
        CountDownLatch gate = new CountDownLatch(2);
        responses.put("one.example", () ->
            afterBothStarted(gate,
                ERP.replace(TWO, ONE).replace("jshERP", "other")));
        responses.put("two.example", () -> afterBothStarted(gate, ERP));
        assertEquals(2, catalog().size());
        responses.put("two.example", () -> {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
        });
        ExternalFeedResultDto fallback = feeds.resolve(FIRMWARE, "cht");
        assertEquals(2, fallback.selections().size());
        assertTrue(fallback
                .sources()
                .stream()
                .anyMatch(s -> s.outcome().equals("FALLBACK")));
        assertEquals(1, feeds.resolve(FIRMWARE, "chs").selections().size());
        feeds.save(two, rule(two, 11), true);
        assertEquals(1, catalog().size());
        responses.put("two.example", () -> ERP);
        assertEquals(2, catalog().size());
        responses.put("two.example", () -> {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_AUTH_REJECTED);
        });
        assertEquals(1, catalog().size());
    }

    @Test
    void aSlowSourceDoesNotHoldBackTheOthers() throws Exception {
        String one = source(ONE);
        String two = source(TWO);
        feeds.save(one, rule(one, 10), true);
        feeds.save(two, rule(two, 20), true);
        CountDownLatch release = new CountDownLatch(1);
        responses.put("two.example", () -> ERP);
        responses.put("one.example", () -> {
            try {
                release.await(4, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return ERP.replace(TWO, ONE);
        });
        try {
            ExternalFeedResultDto result = feeds.resolve(FIRMWARE, "chs");
            assertEquals("FAILED", result.sources().get(0).outcome());
            assertEquals("LIVE", result.sources().get(1).outcome());
            assertEquals(two, result.selections().get(0).sourceId());
        } finally {
            release.countDown();
        }
    }

    @Test
    void manualPreviewAcceptsStringSizesButKeepsItsOwnImportChecks() {
        byte[] bytes = ("{\"packages\":[" + ERP + "]}").getBytes(StandardCharsets.UTF_8);
        ExternalPackageDto item = catalogs
            .preview(new ByteArrayInputStream(bytes))
            .get(0);
        assertEquals(9012L, item.size());
        assertNull(item.md5());
    }

    private String afterBothStarted(CountDownLatch gate, String entry) {
        gate.countDown();
        try {
            return gate.await(2, TimeUnit.SECONDS) ? entry : "";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    @Test
    void adaptersRoundTripAndTestingDoesNotActivateOrPersist() {
        String id = source(TWO);
        responses.put("two.example", () -> ERP);
        ExternalFeedDto initial = feeds.settings(id);
        assertEquals(1, feeds.test(id, initial).accepted());
        assertEquals(initial, feeds.settings(id));
        FeedAdapterDto options = new FeedAdapterDto("POST",
            "DSM",
            true,
            Map.of("lang", "{language}"),
            Map.of(),
            "",
            Map.of(),
            1500,
            1);
        ExternalFeedDto saved = feeds.save(id,
            new ExternalFeedDto(false,
                100,
                List.of(),
                List.of(),
                false,
                initial.revision(),
                options),
            false);
        assertEquals(options, feeds.settings(id).adapter());
        assertFalse(feeds.settings(id).enabled());
        assertThrows(ExternalSourceException.class, () ->
            feeds.test(id, initial));
        feeds.save(id,
            new ExternalFeedDto(false,
                100,
                List.of(),
                List.of(),
                false,
                saved.revision(),
                null),
            false);
        assertNull(feeds.settings(id).adapter());
    }
}

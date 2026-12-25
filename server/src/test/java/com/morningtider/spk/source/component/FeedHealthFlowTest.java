package com.morningtider.spk.source.component;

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

import com.morningtider.spk.feedhealth.dto.FeedHealthDto;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto.Report;
import com.morningtider.spk.feedhealth.exception.FeedHealthException;
import com.morningtider.spk.feedhealth.service.FeedHealthService;
import com.morningtider.spk.source.dto.ExternalFeedDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.ExternalFeedService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.source.service.impl.ExternalCatalogServiceImpl;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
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

/** 真实 SQL、权限和通知落库，目录及链接均由内存样本提供。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-test-password",
        "platform.repository-base-url=https://spk.example",
        "platform.upstream.check-cron=-",
        "SPK_EXTERNAL_CATALOG_HOSTS=one.example,two.example",
        "SPK_EXTERNAL_PACKAGE_HOSTS=one.example",
        "platform.upstream.workflow-runner.enabled=false",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class FeedHealthFlowTest {

    private static final String MODEL = "synology_rtd1619b_223";
    private static final String ONE = "https://one.example/";
    private static final String PACKAGE = """
    {"package":"Sample","version":"1.0","size":3,"checksum":"900150983cd24fb0d6963f7d28e17f72",
    "link":"https://one.example/pkg.spk"}
    """;

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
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
    private FeedHealthService health;

    @Resource
    private ExternalSourceConfigService sources;

    @Resource
    private ExternalFeedService feeds;

    @Resource
    private ExternalCatalogServiceImpl catalogs;

    @Resource
    private ExternalLinkProbe probe;

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSessionTemplate sessionTemplate;

    private Object originalCatalog;
    private Object originalProbe;
    private volatile String entries = PACKAGE;
    private volatile int directories;
    private final ExternalLinkProbeTest.Stub fake =
        new ExternalLinkProbeTest.Stub() {
            @Override
            public byte[] fetch(URI uri) {
                validateCatalogUri(uri);
                directories++;
                if (entries == null) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE);
                return ("{\"packages\":[" + entries + "]}").getBytes(StandardCharsets.UTF_8);
            }
        };

    @BeforeEach
    void intercept() {
        originalCatalog = ReflectionTestUtils.getField(catalogs,
            "externalCatalogClient");
        originalProbe = ReflectionTestUtils.getField(probe, "client");
        ReflectionTestUtils.setField(fake,
            "configuredHosts",
            "one.example,two.example");
        ReflectionTestUtils.setField(catalogs, "externalCatalogClient", fake);
        ReflectionTestUtils.setField(probe, "client", fake);
    }

    @AfterEach
    void restore() {
        ReflectionTestUtils.setField(catalogs,
            "externalCatalogClient",
            originalCatalog);
        ReflectionTestUtils.setField(probe, "client", originalProbe);
    }

    private String source(String url) {
        String id = sources
            .save(null,
                new ExternalSourceConfigDto(null, "示例源", url, "7.4-90080"),
                null)
            .id();
        assertThrows(FeedHealthException.class, () -> health.get(id));
        configure(id, true);
        return id;
    }

    private void configure(String id, boolean enabled) {
        feeds.save(id,
            new ExternalFeedDto(enabled,
                42,
                List.of(),
                List.of("denied"),
                true,
                feeds.settings(id).revision(),
                null),
            true);
    }

    private void expire(String id) {
        sessionTemplate.clearCache();
        db.update("UPDATE spk_feed_health SET checked_at=0 WHERE source_id=?",
            id);
    }

    private Report inspect(String id) {
        expire(id);
        return health.check(id, health.get(id).revision()).report();
    }

    @Test
    void scheduleFlagsFallbackOnceAndNotifiesOnRecovery() {
        String id = source(ONE);
        FeedHealthDto initial = health.get(id);
        assertEquals(0, initial.intervalMinutes());
        health.runDue();
        assertEquals(0, directories);
        assertThrows(FeedHealthException.class, () ->
            health.save(id, initial.revision(), MODEL, 5));
        FeedHealthDto saved = health.save(id, initial.revision(), MODEL, 180);
        assertThrows(FeedHealthException.class, () ->
            health.save(id, initial.revision(), MODEL, 0));
        health.runDue();
        health.runDue();
        Report good = health.get(id).report();
        assertEquals(1, directories);
        assertEquals("VERIFIED", good.sample());
        assertFalse(good.alert());
        assertThrows(FeedHealthException.class, () ->
            health.check(id, saved.revision()));
        entries = null;
        assertEquals("FALLBACK", inspect(id).directory());
        Report backup = inspect(id);
        assertTrue(backup.alert());
        assertEquals(good.lastSuccessAt(), backup.lastSuccessAt());
        assertEquals("SKIPPED", backup.sample());
        assertEquals(1, fake.requests);
        entries = PACKAGE;
        assertFalse(inspect(id).alert());
        assertEquals(List.of("ALERT_OPEN", "ALERT_RESOLVED"),
            db.queryForList("SELECT outcome FROM spk_platform_events WHERE category='EXTERNAL' AND subject_id=? AND outcome LIKE 'ALERT_%' ORDER BY rowid",
                String.class,
                id));
        String stored = db.queryForObject("SELECT report_json FROM spk_feed_health WHERE source_id=?",
            String.class,
            id);
        assertFalse(stored.contains("one.example"));
        assertFalse(stored.contains("90015098"));
        health.save(id, saved.revision(), MODEL, 0);
        expire(id);
        health.runDue();
        assertEquals(4, directories);
        configure(id, true);
        assertNull(health.get(id).report());
        assertThrows(FeedHealthException.class, () ->
            health.check(id, saved.revision()));
        configure(id, false);
        assertThrows(FeedHealthException.class, () -> health.get(id));
    }

    @Test
    void rotatesSamplesRetainsIssuesAndLimitsDuplicatesToRecentCompatiblePeers() {
        String one = source(ONE);
        String two = source("https://two.example/");
        entries =
            PACKAGE +
            "," +
            PACKAGE.replace("Sample", "damaged").replace("90015098", "bad") +
            "," +
            PACKAGE.replace("Sample", "denied") +
            "," +
            PACKAGE.replace("Sample", "Blocked").replace("https://one.example/",
                "http://one.example/") +
            "," +
            PACKAGE.replace("Sample", "Tool");
        Report first = inspect(one);
        assertEquals(1, first.invalidDigests());
        assertEquals(1, first.invalidLinks());
        assertEquals(2, first.candidates());
        assertEquals("Sample", first.sampledId());
        entries = PACKAGE + "," + PACKAGE.replace("Sample", "Tool");
        fake.body = "bad";
        Report broken = inspect(one);
        assertEquals("Tool", broken.sampledId());
        assertEquals("DIGEST", broken.sample());
        assertEquals(1, broken.failureCount());
        fake.body = "abc";
        health.save(one,
            health.get(one).revision(),
            health.get(one).model(),
            15);
        expire(one);
        health.runDue();
        assertEquals("Sample", health.get(one).report().sampledId());
        assertEquals(1, health.get(one).report().failureCount());
        assertFalse(inspect(one).alert());
        entries = PACKAGE.replace("Sample", "SAMPLE");
        assertEquals(List.of("sample"), inspect(two).duplicateIds());
        health.save(two, health.get(two).revision(), MODEL, 0);
        assertNull(health.get(two).report());
        assertFalse(inspect(two).alert());
        assertEquals(6, directories);
    }

    @Test
    void fullDownloadsUseRemainingBudgetAndResumeWithoutStoringBodiesOrUrls() {
        String id = source(ONE);
        FeedHealthDto initial = health.get(id);
        assertEquals(0, initial.budgetMiB());
        assertThrows(FeedHealthException.class, () ->
            health.save(id, initial.revision(), MODEL, 0, -1));
        assertThrows(FeedHealthException.class, () ->
            health.save(id, initial.revision(), MODEL, 0, 16385));
        FeedHealthDto plan = health.save(id, initial.revision(), MODEL, 15, 1);
        assertEquals(1, plan.budgetMiB());
        entries =
            PACKAGE +
            "," +
            PACKAGE.replace("Sample", "Tool").replace(":3,", ":1048576,") +
            "," +
            PACKAGE.replace("Sample", "denied");
        health.runDue();
        Report partial = health.get(id).report();
        assertEquals(1, partial.download().attempted());
        assertEquals(1, partial.download().verified());
        assertEquals(3, partial.download().bytes());
        assertEquals("BUDGET", partial.download().stop());
        assertNull(partial.lastSuccessAt());
        assertEquals(1, fake.requests);
        fake.length = 1048576;
        Report second = inspect(id);
        assertEquals("COMPLETE", second.download().stop());
        assertEquals(2, second.download().processed());
        assertEquals("SIZE", second.failures().getFirst().reason());
        assertEquals("Tool", second.failures().getFirst().packageId());
        assertEquals(2, fake.requests);
        String stored = db.queryForObject("SELECT report_json FROM spk_feed_health WHERE source_id=?",
            String.class,
            id);
        assertFalse(stored.contains("one.example"));
        assertFalse(stored.contains("90015098"));
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM spk_artifacts",
                Integer.class));
        fake.length = -1;
        entries = PACKAGE + "," + PACKAGE.replace("Sample", "Tool");
        Report recovered = inspect(id);
        assertEquals(2, recovered.download().verified());
        assertFalse(recovered.alert());
        assertEquals(4, fake.requests);
        health.save(id, plan.revision(), MODEL, 0, 0);
        assertNull(inspect(id).download());
        assertEquals(5, fake.requests);
    }

    @Test
    void fullDownloadsSkipOversizeStopOnRateLimitAndDiscardStaleSettings() {
        String id = source(ONE);
        health.save(id, health.get(id).revision(), MODEL, 15, 1);
        entries =
            PACKAGE.replace("Sample", "Big").replace(":3,", ":1048577,") +
            "," +
            PACKAGE +
            "," +
            PACKAGE.replace("Sample", "Tool");
        fake.status = 429;
        Report partial = inspect(id);
        assertEquals("LIMITED", partial.download().stop());
        assertEquals("OVERSIZE", partial.failures().getFirst().reason());
        assertEquals(1, fake.requests);
        fake.status = 200;
        Report next = inspect(id);
        assertEquals(3, next.download().processed());
        assertEquals(1, next.download().verified());
        assertEquals(2, next.failureCount());
        assertEquals(2, fake.requests);
        configure(id, true);
        assertEquals(0, health.get(id).budgetMiB());
        assertNull(health.get(id).report());
        inspect(id);
        assertEquals("HEAD_ONLY", health.get(id).report().sample());
    }

    @Test
    void runningLeaseProtectsSourceAndExpiresAfterInterruption() {
        String id = source(ONE);
        FeedHealthDto schedule = health.save(id,
            health.get(id).revision(),
            MODEL,
            15);
        db.update("UPDATE spk_feed_health SET claim='active',claim_until=? WHERE source_id=?",
            System.currentTimeMillis() + 60000,
            id);
        sessionTemplate.clearCache();
        assertTrue(health.get(id).running());
        health.runDue();
        assertThrows(FeedHealthException.class, () ->
            health.check(id, schedule.revision()));
        assertThrows(FeedHealthException.class, () ->
            health.save(id, schedule.revision(), MODEL, 0));
        assertEquals(0, directories);
        db.update("UPDATE spk_feed_health SET claim_until=0 WHERE source_id=?",
            id);
        sessionTemplate.clearCache();
        health.runDue();
        assertFalse(health.get(id).running());
        assertEquals(1, directories);
        expire(id);
        configure(id, true);
        health.runDue();
        assertEquals(1, directories);
        assertEquals(0, health.get(id).intervalMinutes());
    }

    @Test
    void duplicateEvidenceExpiresWithoutRequestingPeer() {
        String one = source(ONE);
        String two = source("https://two.example/");
        entries = PACKAGE + "," + PACKAGE.replace("1.0", "2.0");
        assertEquals(List.of("sample"), inspect(one).duplicateIds());
        entries = PACKAGE;
        assertEquals(List.of("sample"), inspect(two).duplicateIds());
        db.update("UPDATE spk_feed_health SET report_json=json_set(report_json,'$.report.fetchedAt',0) WHERE source_id=?",
            one);
        assertEquals(0, inspect(two).duplicates());
        assertEquals(3, directories);
    }

    @Test
    void adminApiEnforcesAuthorizationAndCsrf() throws Exception {
        String id = source(ONE);
        String path = "/api/admin/sources/feeds/" + id + "/health";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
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
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.intervalMinutes").value(0));
        mvc.perform(post(path + "/check")
                .session(session)
                .param("revision", health.get(id).revision())).andExpect(status().isForbidden());
        mvc.perform(put(path)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .param("revision", health.get(id).revision())
                .param("model", MODEL)
                .param("intervalMinutes", "0"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.model").value(MODEL));
        entries = null;
        mvc.perform(post(path + "/check")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .param("revision", health.get(id).revision()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.report.directory").value("FAILED"));
        assertEquals(1, directories);
        assertEquals(0, fake.requests);
    }
}

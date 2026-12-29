package com.morningtider.spk.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.component.BuildImageArchiveStore;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.platform.component.PlatformSchedules;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.io.InputStream;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/** 用隔离的 SQLite 核对部署继承、旧页面保存、修订冲突及业务读取路径。 */
@SpringBootTest(properties = {
        "platform.admin-password=operation-test",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "SPK_TOOLCHAIN_CACHE_MINUTES=27",
        "SPK_TOOLCHAIN_OFFLINE_HOURS=12",
        "SPK_TOOLCHAIN_PUBLIC_ENABLED=true",
        "SPK_SYNOLOGY_DEPENDENCIES_ENABLED=false",
        "SPK_BUILD_IMAGE_ARCHIVE_BYTES=8192",
        "SPK_BUILD_DEPENDENCY_UPLOAD_BYTES=4096",
        "SPK_WARNING_POLL_MS=58000",
        "SPK_WEBHOOK_POLL_MS=31000",
    })
@AutoConfigureMockMvc
@WithMockUser(roles = "ADMIN")
@Transactional
class OperationsPolicyApiTest {

    private static final String API = "/api/admin/platform/settings/automation";

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("platform.storage", () -> root.resolve("spks").toString());
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () -> root.toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private PlatformSchedules schedules;

    @Resource
    private BuildImageArchiveStore images;

    @Resource
    private BuildDependencyArchiveService dependencies;

    private JsonNode read(String uri) throws Exception {
        return mapper
            .readTree(mvc
                    .perform(get(uri))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private ResultActions save(ObjectNode draft) throws Exception {
        return mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(draft)));
    }

    @Test
    void editsApplyToConsumersAndMissingSectionSurvivesAnOlderClient() throws Exception {
        JsonNode baseline = read("/api/admin/platform/settings/limits").path("operations");
        assertEquals(27, baseline.path("toolchainCacheMinutes").intValue());
        assertEquals(58000, baseline.path("warningPollMs").intValue());
        assertEquals(31000, baseline.path("webhookPollMs").intValue());
        assertEquals(8192, baseline.path("imageArchiveBytes").longValue());
        assertEquals(4096, baseline.path("dependencyUploadBytes").longValue());
        ObjectNode draft = (ObjectNode) read(API);
        assertTrue(draft.path("operations").path("toolchainOfflineHours").isNull());
        draft
            .putObject("operations")
            .put("toolchainCacheMinutes", 3)
            .put("toolchainOfflineHours", 0)
            .put("toolchainPublicEnabled", false)
            .put("imageArchiveBytes", 1024)
            .put("dependencyUploadBytes", 512)
            .put("warningPollMs", 15000)
            .put("webhookPollMs", 10000);
        save(draft).andExpect(status().isOk());
        JsonNode cache = read("/api/admin/toolchains/cache");
        assertEquals(3, cache.path("ttlMinutes").intValue());
        assertEquals(0, cache.path("offlineHours").intValue());
        assertTrue(read("/api/admin/toolchains")
                .required("automaticTemplates")
                .isEmpty());
        assertEquals(1024,
            read("/api/admin/build-images").path("maxArchiveBytes").longValue());
        assertEquals(512,
            read("/api/admin/build-dependencies")
                .path("maxUploadBytes")
                .longValue());
        assertEquals(BuildErrorCode.BUILD_IMAGE_ARCHIVE_TOO_LARGE.getCode(),
            assertThrows(BuildException.class, () ->
                images.store(InputStream.nullInputStream(),
                    2048,
                    "sha256:" + "a".repeat(64))).getErrorCode());
        assertEquals(BuildErrorCode.BUILD_DEPENDENCY_TOO_LARGE.getCode(),
            assertThrows(BuildException.class, () ->
                dependencies.upload(InputStream.nullInputStream(), 513, null)).getErrorCode());
        ObjectNode legacy = (ObjectNode) read(API);
        JsonNode saved = legacy.remove("operations");
        legacy.put("queueMinutes", 90);
        save(legacy).andExpect(status().isOk());
        assertEquals(saved, read(API).path("operations"));
        assertEquals(saved, read(API + "/1").path("operations"));
        ObjectNode reset = (ObjectNode) read(API);
        reset.putObject("operations");
        save(reset).andExpect(status().isOk());
        assertEquals(settings.operationLimits(), settings.operations());
        assertFalse(read("/api/admin/toolchains")
                .required("automaticTemplates")
                .isEmpty());
        save(draft).andExpect(status().isConflict());
    }

    @Test
    @DirtiesContext
    void pollersSwitchOnlyAfterACommittedRevision() throws Exception {
        Object warning = ReflectionTestUtils.getField(schedules, "warningPoll");
        Object delivery = ReflectionTestUtils.getField(schedules,
            "webhookPoll");
        ObjectNode draft = (ObjectNode) read(API);
        draft
            .putObject("operations")
            .put("warningPollMs", 19000)
            .put("webhookPollMs", 25000);
        save(draft).andExpect(status().isOk());
        assertEquals(58000L,
            ReflectionTestUtils.getField(warning, "delayMillis"));
        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertEquals(58000L,
            ReflectionTestUtils.getField(warning, "delayMillis"));
        assertEquals(31000L,
            ReflectionTestUtils.getField(delivery, "delayMillis"));
        TestTransaction.start();
        save(draft).andExpect(status().isOk());
        TestTransaction.flagForCommit();
        TestTransaction.end();
        assertEquals(19000L,
            ReflectionTestUtils.getField(warning, "delayMillis"));
        assertEquals(25000L,
            ReflectionTestUtils.getField(delivery, "delayMillis"));
    }

    @Test
    void rejectsInvalidIntervalsAndAttemptsToRaiseDeploymentLimits() throws Exception {
        ObjectNode draft = mapper.valueToTree(AutomationSettings.defaults());
        draft.putObject("operations").put("warningPollMs", 4999);
        save(draft).andExpect(status().isBadRequest());
        draft.putObject("operations").put("toolchainCacheMinutes", 1441);
        save(draft).andExpect(status().isBadRequest());
        draft.putObject("operations").put("toolchainOfflineHours", -1);
        save(draft).andExpect(status().isBadRequest());
        draft.putObject("operations").put("synologyDependenciesEnabled", true);
        save(draft).andExpect(status().isBadRequest());
        draft.putObject("operations").put("dependencyUploadBytes", 4097);
        save(draft).andExpect(status().isBadRequest());
        draft.putObject("operations").put("imageArchiveBytes", 8193);
        save(draft).andExpect(status().isBadRequest());
        assertEquals(0, settings.automation().revision());
    }
}

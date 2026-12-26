package com.morningtider.spk.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkPublicationEventDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.repository.dto.RetentionPolicyDto;
import com.morningtider.spk.repository.dto.RetentionRunDto;
import com.morningtider.spk.repository.entity.RetentionArtifactDo;
import com.morningtider.spk.repository.entity.RetentionPolicyDo;
import com.morningtider.spk.repository.mapper.RepositoryRetentionMapper;
import com.morningtider.spk.repository.service.RepositoryRetentionService;
import com.morningtider.spk.repository.service.RepositoryRetentionService.Item;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 通过临时 SQLite 库与真实 SPK 验证管理权限、预览、保护范围和清理生命周期。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=retention-fixture-password",
        "platform.private-package-ids=retention-private",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    DirtiesContextTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class RepositoryRetentionTest {

    private static final String PATH = "/api/admin/repository/retention";
    private static final String BODY = """
    {"enabled":true,"keepHistory":0,"minimumAgeDays":0,"dailyTime":"05:30"}
    """;
    private static final RetentionPolicyDto LATEST = new RetentionPolicyDto(true,
        0,
        0,
        "05:30");

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private RepositoryRetentionService retention;

    @Resource
    private RepositoryRetentionMapper mapper;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private SqlSession sqlSession;

    @Resource
    private PackageStore packages;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("platform.storage", () ->
            storage.resolve("spks").toString());
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        registry.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void onlyAdministratorsCanPreviewOrExplicitlyEnableCleanup() throws Exception {
        String old = published("demo", "1.0");
        published("demo", "2.0");
        Path file = packages.file(old);
        mvc.perform(get(PATH).param("packageId", "demo")).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH)
                .param("packageId", "demo")
                .with(user("reader"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put(PATH)
                .param("packageId", "demo")
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY)).andExpect(status().isForbidden());
        mvc.perform(get(PATH)
                .param("packageId", "demo")
                .with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageId").value("demo"))
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.enabled").value(false))
            .andExpect(jsonPath("$.data.keepHistory").value(2))
            .andExpect(jsonPath("$.data.minimumAgeDays").value(0))
            .andExpect(jsonPath("$.data.dailyTime").value("03:00"))
            .andExpect(jsonPath("$.data.zone").value("Asia/Shanghai"));
        for (String invalid : List.of(BODY.replace("true", "null"),
            BODY.replace(":0,", ":-1,"),
            BODY.replace("History\":0", "History\":101"),
            BODY.replace("Days\":0", "Days\":3651"),
            BODY.replace("05:30", "24:00"))) {
            mvc.perform(put(PATH)
                    .param("packageId", "demo")
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid)).andExpect(status().isBadRequest());
        }
        mvc.perform(post(PATH + "/preview")
                .param("packageId", "demo")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageId").value("demo"))
            .andExpect(jsonPath("$.data.count").value(1))
            .andExpect(jsonPath("$.data.sizeBytes").value(Files.size(file)))
            .andExpect(jsonPath("$.data.items[0].id").value(old))
            .andExpect(jsonPath("$.data.items[0].publishedAt").isString());
        retention.runDue(Instant.now().plus(1, ChronoUnit.DAYS));
        assertFalse(retention.status("demo").policy().enabled());
        assertNull(retention.status("demo").lastRunAt());
        assertFalse(Files.exists(index(file)));
        assertNull(mapper.selectById("demo"));
        mvc.perform(put(PATH)
                .param("packageId", "demo")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageId").value("demo"))
            .andExpect(jsonPath("$.data.enabled").value(true))
            .andExpect(jsonPath("$.data.keepHistory").value(0));
        assertTrue(Files.exists(file));
        assertEquals("PUBLISHED", packages.find(old, false).getState());
        assertEquals("admin", mapper.selectById("demo").getUpdatedBy());
    }

    @Test
    void previewAndSaveRejectCoercedPolicyValues() throws Exception {
        published("strict", "1.0");
        for (String invalid : List.of(BODY.replace("true", "-1"),
            BODY.replace("true", "\"true\""),
            BODY.replace("History\":0", "History\":-0.7"),
            BODY.replace("History\":0", "History\":4294967296"),
            BODY.replace("Days\":0", "Days\":0.8"),
            BODY.replace("Days\":0", "Days\":\"0\""))) {
            mvc.perform(post(PATH + "/preview")
                    .param("packageId", "strict")
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid)).andExpect(status().isBadRequest());
            mvc.perform(put(PATH)
                    .param("packageId", "strict")
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalid)).andExpect(status().isBadRequest());
        }
        assertNull(mapper.selectById("strict"));
    }

    @Test
    void allEndpointsRequireAnExistingPackageId() throws Exception {
        for (String parameter : List.of("",
            "?packageId=",
            "?packageId=bad/name",
            "?packageId=absent")) {
            int expected = parameter.endsWith("absent") ? 404 : 400;
            mvc.perform(get(PATH + parameter).with(user("admin").roles("ADMIN"))).andExpect(status().is(expected));
            mvc.perform(put(PATH + parameter)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(BODY)).andExpect(status().is(expected));
            mvc.perform(post(PATH + "/preview" + parameter)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(BODY)).andExpect(status().is(expected));
            mvc.perform(post(PATH + "/run" + parameter)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(new RetentionRunDto(LATEST, List.of("test"))))).andExpect(status().is(expected));
        }
        assertEquals(0L, mapper.selectCount(null));
    }

    @Test
    void manualRunRequiresAdminCsrfAndAnEnabledMatchingSavedPolicy() throws Exception {
        String old = published("guarded", "1.0");
        published("guarded", "2.0");
        RetentionRunDto request = new RetentionRunDto(LATEST, List.of(old));
        mvc.perform(run("guarded", request).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(run("guarded", request).with(user("reader")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(run("guarded", request).with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(confirmed("guarded", request)).andExpect(status().isConflict());
        retention.save("guarded",
            new RetentionPolicyDto(false, 0, 0, "05:30"),
            "owner");
        mvc.perform(confirmed("guarded", request)).andExpect(status().isConflict());
        retention.save("guarded",
            new RetentionPolicyDto(true, 0, 0, "07:00"),
            "owner");
        mvc.perform(confirmed("guarded", request)).andExpect(status().isConflict());
        retention.save("guarded", LATEST, "owner");
        for (RetentionRunDto invalid : List.of(new RetentionRunDto(null, List.of(old)),
            new RetentionRunDto(new RetentionPolicyDto(true, -1, 0, "05:30"),
                List.of(old)),
            new RetentionRunDto(LATEST, List.of()),
            new RetentionRunDto(LATEST, List.of("bad/id")),
            new RetentionRunDto(LATEST, Collections.nCopies(101, old)))) {
            mvc.perform(confirmed("guarded", invalid)).andExpect(status().isBadRequest());
        }
        assertNull(retention.status("guarded").lastRunAt());
        assertEquals("PUBLISHED", packages.find(old, false).getState());
        assertTrue(Files.exists(packages.file(old)));
    }

    @Test
    void manualRunRefusesTruncatedDuplicateOrChangedPreviewsAndRechecksRetainedFile() throws Exception {
        String first = published("changed", "1.0");
        String second = published("changed", "2.0");
        retention.save("changed", LATEST, "admin");
        RetentionRunDto before = new RetentionRunDto(LATEST,
            ids("changed", LATEST));
        String latest = published("changed", "3.0");
        mvc.perform(confirmed("changed", before)).andExpect(status().isConflict());
        mvc.perform(confirmed("changed",
                new RetentionRunDto(LATEST, List.of(first, first)))).andExpect(status().isConflict());
        mvc.perform(confirmed("changed",
                new RetentionRunDto(LATEST, List.of(first, latest)))).andExpect(status().isConflict());
        RetentionRunDto current = new RetentionRunDto(LATEST,
            ids("changed", LATEST));
        jdbc.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('changed','token',?,?)",
            first,
            Long.MAX_VALUE);
        sqlSession.clearCache();
        mvc.perform(confirmed("changed", current)).andExpect(status().isConflict());
        jdbc.update("UPDATE spk_dsm_acceptance_sources SET expires_at=0");
        sqlSession.clearCache();
        Path file = packages.file(latest);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 1;
        Files.write(file, bytes);
        mvc.perform(confirmed("changed", current)).andExpect(status().isConflict());
        assertNull(retention.status("changed").lastRunAt());
        for (String id : List.of(first, second)) {
            assertEquals("PUBLISHED", packages.find(id, false).getState());
            assertTrue(Files.exists(packages.file(id)));
        }
    }

    @Test
    @DirtiesContext
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void manualRunCleansOnlyConfirmedVersionsAndKeepsScheduleAndOperator() throws Exception {
        String old = published("retention-fixture", "3.13.0-10101");
        String second = published("retention-fixture", "3.13.0-10102");
        String third = published("retention-fixture", "3.13.0-10103");
        String latest = published("retention-fixture", "3.13.0-10107");
        String pending = published("retention-fixture", "3.13.0-10100");
        Path file = packages.file(old);
        Path pendingFile = packages.file(pending);
        markPublishedPurgePending(pending);
        String other = published("unrelated", "1.0");
        published("unrelated", "2.0");
        retention.save("unrelated", LATEST, "owner");
        RetentionPolicyDto keepThree = new RetentionPolicyDto(true,
            2,
            0,
            "03:00");
        retention.save("retention-fixture", keepThree, "owner");
        RetentionPolicyDo original = mapper.selectById("retention-fixture");
        RetentionRunDto request = new RetentionRunDto(keepThree,
            ids("retention-fixture", keepThree));
        assertEquals(List.of(old), request.artifactIds());
        mvc.perform(confirmed("retention-fixture", request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.packageId").value("retention-fixture"))
            .andExpect(jsonPath("$.data.keepHistory").value(2))
            .andExpect(jsonPath("$.data.lastDeleted").value(1))
            .andExpect(jsonPath("$.data.lastFailed").value(0))
            .andExpect(jsonPath("$.data.lastRunAt").isString());
        mvc.perform(confirmed("retention-fixture", request)).andExpect(status().isConflict());
        assertEquals(0, mapper.claimManualRun(original));
        assertEquals(original.getNextRunAt(),
            mapper.selectById("retention-fixture").getNextRunAt());
        assertEquals("owner",
            mapper.selectById("retention-fixture").getUpdatedBy());
        assertFalse(Files.exists(file));
        assertEquals("PURGED", packages.find(old, false).getState());
        assertEquals(List.of("operator", "operator"),
            packages
                .publicationHistory(old)
                .stream()
                .filter(event -> event.newState().startsWith("PURG"))
                .map(SpkPublicationEventDto::actor)
                .toList());
        assertTrue(Files.exists(pendingFile));
        assertNull(retention.status("unrelated").lastRunAt());
        for (String id : List.of(second, third, latest, other)) {
            assertEquals("PUBLISHED", packages.find(id, false).getState());
        }
    }

    @Test
    @DirtiesContext
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void simultaneousManualRunsClaimTheWholePreviewOnce() throws Exception {
        String first = published("concurrent", "1.0");
        String second = published("concurrent", "2.0");
        published("concurrent", "3.0");
        retention.save("concurrent", LATEST, "admin");
        RetentionRunDto request = new RetentionRunDto(LATEST,
            ids("concurrent", LATEST));
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> one = executor.submit(() ->
                mvc
                    .perform(confirmed("concurrent", request))
                    .andReturn()
                    .getResponse()
                    .getStatus());
            Future<Integer> two = executor.submit(() ->
                mvc
                    .perform(confirmed("concurrent", request))
                    .andReturn()
                    .getResponse()
                    .getStatus());
            assertEquals(List.of(200, 409),
                List.of(one.get(), two.get()).stream().sorted().toList());
        }
        assertEquals(2, retention.status("concurrent").lastDeleted());
        for (String id : List.of(first, second)) {
            assertEquals("PURGED", packages.find(id, false).getState());
            assertEquals(4, packages.publicationHistory(id).size());
        }
    }

    private MockHttpServletRequestBuilder run(String packageId,
        RetentionRunDto request) throws IOException {
        return post(PATH + "/run")
            .param("packageId", packageId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(request));
    }

    private MockHttpServletRequestBuilder confirmed(String packageId,
        RetentionRunDto request) throws IOException {
        return run(packageId, request)
            .with(user("operator").roles("ADMIN"))
            .with(csrf());
    }

    @Test
    void migrationCopiesLegacyPolicyOnceWithoutDuplicatingGlobalResultsOrEnablingNewPackages() throws Exception {
        published("existing", "1.0");
        published("existing", "2.0");
        published("other", "1.0");
        jdbc.update("""
            INSERT INTO spk_repository_retention (id,enabled,keep_history,minimum_age_days,daily_time,revision,
                updated_by,next_run_at,last_run_at,last_deleted,last_failed)
            VALUES (1,1,5,8,'06:00',7,'owner',2000000000000,'2026-01-01T00:00:00Z',99,2)
            """);
        ResourceDatabasePopulator schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql"));
        schema.execute(jdbc.getDataSource());
        assertEquals(2L, mapper.selectCount(null));
        RetentionPolicyDto migrated = new RetentionPolicyDto(true,
            5,
            8,
            "06:00");
        assertEquals(migrated, retention.status("existing").policy());
        assertEquals(migrated, retention.status("other").policy());
        assertNull(retention.status("other").lastRunAt());
        assertEquals(0, retention.status("other").lastDeleted());
        assertEquals(2000000000000L,
            mapper.selectById("existing").getNextRunAt());
        assertEquals("owner", mapper.selectById("existing").getUpdatedBy());
        assertEquals(0,
            jdbc.queryForObject("SELECT enabled FROM spk_repository_retention WHERE id=1",
                Integer.class));
        RetentionPolicyDto changed = new RetentionPolicyDto(false,
            1,
            0,
            "08:00");
        retention.save("existing", changed, "admin");
        published("new", "1.0");
        schema.execute(jdbc.getDataSource());
        assertEquals(changed, retention.status("existing").policy());
        assertEquals(migrated, retention.status("other").policy());
        assertNull(mapper.selectById("new"));
        assertEquals(new RetentionPolicyDto(false, 2, 0, "03:00"),
            retention.status("new").policy());
    }

    @Test
    void identicalDisplayNamesAndRevisionsNeverShareRulesClaimsOrRetries() throws Exception {
        String first = published("first",
            "1.0",
            "geminilake",
            "displayname=\"Demo\"");
        String firstLatest = published("first",
            "2.0",
            "geminilake",
            "displayname=\"Demo\"");
        String second = published("second",
            "1.0",
            "geminilake",
            "displayname=\"Demo\"");
        String secondLatest = published("second",
            "2.0",
            "geminilake",
            "displayname=\"Demo\"");
        String pending = published("second", "0.9");
        Path pendingFile = packages.file(pending);
        markPublishedPurgePending(pending);
        retention.save("first", LATEST, "admin");
        assertFalse(retention.status("second").policy().enabled());
        RetentionPolicyDto keepSecond = new RetentionPolicyDto(true,
            1,
            30,
            "09:00");
        retention.save("second", keepSecond, "admin");
        assertEquals(List.of(first), ids("first", LATEST));
        assertEquals(List.of(second), ids("second", LATEST));
        assertTrue(ids("second", keepSecond).isEmpty());
        RetentionPolicyDo policy = mapper.selectById("first");
        Instant due = Instant.ofEpochMilli(policy.getNextRunAt());
        jdbc.update("UPDATE spk_package_retention SET next_run_at=? WHERE package_id='second'",
            due.toEpochMilli());
        RetentionArtifactDo other = mapper
            .published("second", 1, due.toEpochMilli())
            .stream()
            .filter(row -> row.id().equals(second))
            .findFirst()
            .orElseThrow();
        assertEquals(0,
            mapper.claimPurge(other,
                List.of(secondLatest),
                policy,
                due.toEpochMilli()));
        assertTrue(mapper.pending(policy, null, due.toEpochMilli()).isEmpty());
        jdbc.update("UPDATE spk_package_retention SET next_run_at=? WHERE package_id='second'",
            due.plusSeconds(3600).toEpochMilli());
        retention.runDue(due);
        assertEquals("PURGED", packages.find(first, false).getState());
        assertEquals("PUBLISHED", packages.find(firstLatest, false).getState());
        assertEquals(1, retention.status("first").lastDeleted());
        assertNull(retention.status("second").lastRunAt());
        assertTrue(Files.exists(pendingFile));
        assertEquals("PUBLISHED", packages.find(second, false).getState());
        retention.runDue(due.plusSeconds(3600));
        assertEquals(1, retention.status("second").lastDeleted());
        assertEquals(due.toString(), retention.status("first").lastRunAt());
        assertFalse(Files.exists(pendingFile));
        assertEquals("PUBLISHED", packages.find(second, false).getState());
        assertEquals(keepSecond, retention.status("second").policy());
    }

    @Test
    void removingLastVersionClearsOnlyThatPackagesPolicy() throws Exception {
        String older = upload("reused", "1.0", "geminilake", "");
        String newer = upload("reused", "2.0", "geminilake", "");
        published("other", "1.0");
        retention.save("reused", LATEST, "admin");
        retention.save("other", LATEST, "admin");
        packages.deleteUnpublished(older);
        assertTrue(retention.status("reused").policy().enabled());
        packages.deleteUnpublished(newer);
        assertNull(mapper.selectById("reused"));
        upload("reused", "3.0", "geminilake", "");
        assertFalse(retention.status("reused").policy().enabled());
        assertTrue(retention.status("other").policy().enabled());
    }

    @Test
    void keepsDistinctNumericVersionsPerTargetAndSkipsUnpublishedStates() throws Exception {
        published("demo", "1.10");
        published("demo", "1.10.0");
        String ninth = published("demo", "1.9");
        String eighth = published("demo", "1.8");
        String seventh = published("demo", "1.7");
        published("demo", "legacy");
        published("other", "1.0");
        published("demo", "1.0", "armv8", "");
        published("demo", "1.1", "geminilake", "os_max_ver=\"7.2-70000\"");
        published("demo",
            "1.2",
            "geminilake",
            "model=\"synology_geminilake_920+\"");
        published("demo", "1.3", "geminilake", "exclude_arch=\"x86_64\"");
        published("demo", "1.4", "geminilake", "beta=\"yes\"");
        packages.state(published("demo", "2.0"), "UNLISTED", "admin");
        packages.state(published("demo", "3.0"), "WITHDRAWN", "admin");
        upload("demo", "4.0", "geminilake", "");
        packages.state(upload("demo", "5.0", "geminilake", ""),
            "APPROVED",
            "admin");
        assertEquals(List.of(seventh),
            ids("demo", retention.status("demo").policy()));
        assertEquals(List.of(ninth, eighth, seventh), ids("demo", LATEST));
        packages.pauseAutomaticPublication("demo", "admin");
        assertTrue(ids("demo", LATEST).isEmpty());
    }

    @Test
    void protectsLastPublicationTimeAndRejectsDamagedNewerFiles() throws Exception {
        String old = published("age", "1.0");
        String newer = published("age", "1.1");
        RetentionPolicyDto policy = new RetentionPolicyDto(false,
            0,
            5,
            "03:00");
        assertTrue(ids("age", policy).isEmpty());
        jdbc.update("UPDATE spk_publication_events SET occurred_at = '2000-01-01T00:00:00Z' WHERE artifact_id = ?",
            old);
        // 测试在同一事务通过 JDBC 调整发布时间，同毫秒的两次预览不能复用 MyBatis 旧结果。
        sqlSession.clearCache();
        assertEquals(List.of(old), ids("age", policy));
        packages.state(old, "UNLISTED", "admin");
        packages.state(old, "PUBLISHED", "admin");
        assertTrue(ids("age", policy).isEmpty());
        assertEquals(List.of(old), ids("age", LATEST));
        Files.write(packages.file(newer), new byte[1]);
        assertTrue(ids("age", LATEST).isEmpty());
    }

    @Test
    void protectsLiveReferencesSharedFilesAndPinnedResources() throws Exception {
        String acceptance = published("refs", "1.0");
        String pinned = published("refs", "1.1");
        String workflow = published("refs", "1.2");
        String node = published("refs", "1.3");
        String linked = published("refs", "1.4");
        String building = published("refs", "1.5");
        String unused = published("refs", "1.6");
        published("refs", "2.0");
        jdbc.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('refs','token',?,?)",
            acceptance,
            Long.MAX_VALUE);
        jdbc.update("""
            INSERT INTO spk_upstream_resource_revisions VALUES ('revision','resource',1,'resource','UPLOAD',
                json_object('artifactId', ?),0,0)
            """,
            pinned);
        jdbc.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('project','p','','WORKSPACE','','')
            """);
        jdbc.update("""
            INSERT INTO upstream_workflows VALUES ('project',0,'revision',
                json_array(json_object('kind','USE_SPK','value',?)))
            """,
            workflow);
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES ('run','project','revision','[]','{}','WAITING',0,0,0)
            """);
        jdbc.update("""
            INSERT INTO upstream_workflow_runtime VALUES ('run',json_object('node',json_object('outputs',json_object('artifactId',?))))
            """,
            node);
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,artifact_id)
            VALUES ('build','project','','WORKSPACE','','','','RUNNING','',?)
            """,
            building);
        Files.createLink(storage.resolve("shared.spk"), packages.file(linked));
        assertEquals(List.of(unused), ids("refs", LATEST));
        jdbc.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED'");
        jdbc.update("UPDATE spk_dsm_acceptance_sources SET expires_at=0");
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED'");
        sqlSession.clearCache();
        assertEquals(List.of(unused, building, node, acceptance),
            ids("refs", LATEST));
    }

    @Test
    void stalePlanCannotClaimAfterRollbackNewReferenceOrPolicyChange() throws Exception {
        String old = published("stale", "1.0");
        String newer = published("stale", "1.1");
        retention.save("stale", LATEST, "admin");
        long now = System.currentTimeMillis();
        RetentionPolicyDo snapshot = mapper.selectById("stale");
        RetentionArtifactDo candidate = mapper
            .published("stale", 1, now)
            .stream()
            .filter(row -> row.id().equals(old))
            .findFirst()
            .orElseThrow();
        packages.state(newer, "UNLISTED", "admin");
        assertEquals(0,
            mapper.claimPurge(candidate, List.of(newer), snapshot, now));
        packages.state(newer, "PUBLISHED", "admin");
        jdbc.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('stale','token',?,?)",
            old,
            Long.MAX_VALUE);
        assertEquals(0,
            mapper.claimPurge(candidate, List.of(newer), snapshot, now));
        jdbc.update("UPDATE spk_dsm_acceptance_sources SET expires_at=0");
        retention.save("stale",
            new RetentionPolicyDto(false, 2, 0, "05:30"),
            "admin");
        assertEquals(0,
            mapper.claimPurge(candidate, List.of(newer), snapshot, now));
        assertEquals("PUBLISHED", packages.find(old, false).getState());
    }

    @Test
    void catchingUpBeforeTodaysScheduleKeepsTodaysRun() throws Exception {
        published("schedule", "1.0");
        retention.save("schedule",
            new RetentionPolicyDto(true, 2, 0, "03:00"),
            "admin");
        Instant yesterday = Instant.ofEpochMilli(mapper.selectById("schedule").getNextRunAt());
        Instant today = yesterday.plus(1, ChronoUnit.DAYS);
        Instant catchUp = today.minus(1, ChronoUnit.HOURS);
        retention.runDue(catchUp);
        assertEquals(catchUp.toString(),
            retention.status("schedule").lastRunAt());
        assertEquals(today.toEpochMilli(),
            mapper.selectById("schedule").getNextRunAt());
        retention.runDue(today);
        assertEquals(today.toString(),
            retention.status("schedule").lastRunAt());
        assertEquals(today.plus(1, ChronoUnit.DAYS).toEpochMilli(),
            mapper.selectById("schedule").getNextRunAt());
    }

    @Test
    void manualRetryRechecksPolicyReferencesAndFiles() throws Exception {
        String id = published("manual", "1.0");
        published("manual", "2.0");
        Path file = packages.file(id);
        Path index = Files.writeString(index(file), "{}");
        markPublishedPurgePending(id);
        manualPurge(id, 409);
        retention.save("manual", LATEST, "admin");
        byte[] original = Files.readAllBytes(file);
        byte[] replaced = original.clone();
        replaced[0] ^= 1;
        Files.write(file, replaced);
        manualPurge(id, 409);
        assertTrue(Files.exists(file));
        Files.write(file, original);
        Path sharedIndex = Files.createLink(storage.resolve("shared-index"),
            index);
        manualPurge(id, 409);
        Files.delete(sharedIndex);
        jdbc.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('manual','token',?,?)",
            id,
            Long.MAX_VALUE);
        manualPurge(id, 409);
        jdbc.update("UPDATE spk_dsm_acceptance_sources SET expires_at=0");
        packages.pauseAutomaticPublication("manual", "admin");
        manualPurge(id, 409);
        packages.resumeAutomaticPublication("manual");
        retention.save("manual",
            new RetentionPolicyDto(false, 0, 0, "05:30"),
            "admin");
        manualPurge(id, 409);
        assertTrue(Files.exists(file));
        assertTrue(Files.exists(index));
        assertEquals("PURGING", packages.find(id, false).getState());
        retention.save("manual", LATEST, "admin");
        manualPurge(id, 200);
        assertFalse(Files.exists(file));
        assertFalse(Files.exists(index));
        assertEquals("PURGED", packages.find(id, false).getState());
    }

    private void manualPurge(String id, int expectedStatus) throws Exception {
        mvc.perform(post("/api/admin/packages/{id}/purge", id)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().is(expectedStatus));
    }

    private void markPublishedPurgePending(String id) {
        jdbc.update("UPDATE spk_artifacts SET state='PURGING' WHERE id=?", id);
        jdbc.update("""
            INSERT INTO spk_publication_events VALUES (?, ?, 'PUBLISHED', 'PURGING',
                'system:repository-retention', '2026-01-01T00:00:00Z')
            """,
            "retry-" + id,
            id);
        sqlSession.clearCache();
    }

    @Test
    void retryProtectsPrivateAndReplacedPackagesUntilOriginalIsRestored() throws Exception {
        String old = published("replaced", "1.0");
        String privateId = upload("retention-private", "1.0", "geminilake", "");
        Path file = packages.file(old);
        Path privateFile = storage.resolve("spks").resolve(privateId + ".spk");
        markPublishedPurgePending(old);
        markPublishedPurgePending(privateId);
        retention.save("replaced", LATEST, "admin");
        retention.save("retention-private", LATEST, "admin");
        manualPurge(privateId, 409);
        assertTrue(Files.exists(privateFile));
        Instant due = Instant.ofEpochMilli(mapper.selectById("replaced").getNextRunAt());
        byte[] original = Files.readAllBytes(file);
        byte[] replaced = original.clone();
        replaced[0] ^= 1;
        Files.write(file, replaced);
        retention.runDue(due);
        assertEquals(0, retention.status("replaced").lastDeleted());
        assertTrue(Files.exists(file));
        Files.write(file, new byte[1]);
        retention.runDue(due.plus(1, ChronoUnit.DAYS));
        assertEquals(1L, Files.size(file));
        Files.write(file, original);
        retention.runDue(due.plus(2, ChronoUnit.DAYS));
        assertEquals("PURGED", packages.find(old, false).getState());
        assertFalse(Files.exists(file));
        assertEquals("PURGING", packages.find(privateId, false).getState());
        assertTrue(Files.exists(privateFile));
        assertEquals(1, retention.status("retention-private").lastFailed());
    }

    @Test
    @DirtiesContext
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void retriesOnlyClaimedPurgesAfterFailureAndChecksTheRetainedDigest() throws Exception {
        String old = published("retry", "1.0");
        String current = published("retry", "2.0");
        Path file = packages.file(old);
        Path newer = packages.file(current);
        byte[] original = Files.readAllBytes(newer);
        byte[] changed = original.clone();
        changed[changed.length - 1] = 1;
        Files.write(newer, changed);
        retention.save("retry", LATEST, "admin");
        Instant due = Instant.ofEpochMilli(mapper.selectById("retry").getNextRunAt());
        retention.runDue(due);
        assertEquals("PUBLISHED", packages.find(old, false).getState());
        assertTrue(Files.exists(file));

        Files.write(newer, original);
        jdbc.execute("""
            CREATE TEMP TRIGGER fail_purge BEFORE UPDATE ON spk_artifacts
            WHEN NEW.state = 'PURGED'
            BEGIN SELECT RAISE(ABORT, 'simulate failure after unlink'); END
            """);
        retention.runDue(due.plus(1, ChronoUnit.DAYS));
        assertEquals(1, retention.status("retry").lastFailed());
        assertEquals("PURGING", packages.find(old, false).getState());
        assertFalse(Files.exists(file));
        jdbc.execute("DROP TRIGGER fail_purge");
        retention.runDue(due.plus(2, ChronoUnit.DAYS));
        assertEquals(1, retention.status("retry").lastDeleted());
        assertEquals("PURGED", packages.find(old, false).getState());
        assertEquals(4, packages.publicationHistory(old).size());
    }

    @Test
    @DirtiesContext
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void dueJobClaimsOncePurgesFilesAndKeepsQueryableHistory() throws Exception {
        String old = published("cleanup", "1.1");
        String current = published("cleanup", "1.2");
        Path file = packages.file(old);
        Files.writeString(index(file), "{}");
        retention.save("cleanup", LATEST, "admin");
        Instant due = Instant.ofEpochMilli(mapper.selectById("cleanup").getNextRunAt());
        assertEquals("05:30",
            due.atZone(ZoneId.of("Asia/Shanghai")).toLocalTime().toString());
        retention.runDue(due.minusMillis(1));
        assertTrue(Files.exists(file));
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> one = executor.submit(() -> retention.runDue(due));
            Future<?> two = executor.submit(() -> retention.runDue(due));
            one.get();
            two.get();
        }
        assertEquals(1, retention.status("cleanup").lastDeleted());
        assertEquals(0, retention.status("cleanup").lastFailed());
        assertEquals(due.toString(), retention.status("cleanup").lastRunAt());
        assertFalse(Files.exists(file));
        assertFalse(Files.exists(index(file)));
        assertEquals("PURGED", packages.find(old, false).getState());
        assertEquals("PUBLISHED", packages.find(current, false).getState());
        assertTrue(Files.exists(packages.file(current)));
        assertEquals(List.of("APPROVED", "PUBLISHED", "PURGED", "PURGING"),
            packages
                .publicationHistory(old)
                .stream()
                .map(SpkPublicationEventDto::newState)
                .sorted()
                .toList());
        assertEquals(1L,
            packages
                .pageForAdmin(1, 10, "", true, null, "", "", false)
                .versionCounts()
                .get("cleanup"));
        assertEquals(old,
            packages
                .pageForAdmin(1, 10, "", false, null, "", "PURGED", false)
                .items()
                .getFirst()
                .getId());
        retention.runDue(due.plus(1, ChronoUnit.DAYS));
        assertEquals(0, retention.status("cleanup").lastDeleted());
        assertEquals(4, packages.publicationHistory(old).size());
    }

    private List<String> ids(String packageId, RetentionPolicyDto policy) {
        return retention
            .preview(packageId, policy)
            .items()
            .stream()
            .map(Item::id)
            .toList();
    }

    private Path index(Path file) {
        return file.resolveSibling(file.getFileName() + ".dsm-v1.json");
    }

    @Test
    void deletesOnlyTheWithdrawnVersionAfterANewerReleaseForTheSameArchitecture() throws Exception {
        String old = published("example", "3.3.9-1");
        Path file = packages.file(old);
        packages.state(old, "WITHDRAWN", "admin");
        String newer = published("example", "3.3.10-3");
        jdbc.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('test','token',?,?)",
            old,
            Long.MAX_VALUE);
        mvc.perform(deleteVersion(old))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010046"));
        assertTrue(Files.exists(file));
        jdbc.update("UPDATE spk_dsm_acceptance_sources SET expires_at=0 WHERE artifact_id=?",
            old);
        mvc.perform(deleteVersion(old)).andExpect(status().isOk());
        assertFalse(Files.exists(file));
        assertEquals(0,
            jdbc.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE id=?",
                Integer.class,
                old));
        assertEquals("PUBLISHED", packages.find(newer, true).getState());
        assertTrue(Files.exists(packages.file(newer)));
    }

    @Test
    void deletesAllWithdrawnVersionsAndKeepsAutomaticPublicationMonotonic() throws Exception {
        String oldest = published("qBittorrent", "5.3.1-4", "x86_64", "");
        String middle = published("qBittorrent", "5.3.1-5", "x86_64", "");
        String newest = published("qBittorrent", "5.3.2-1", "x86_64", "");
        String other = published("other", "1.0");
        retention.save("qBittorrent", LATEST, "admin");
        List<String> versions = List.of(middle, newest, oldest);
        for (String id : versions) {
            packages.state(id, "WITHDRAWN", "admin");
        }
        assertTrue(ids("qBittorrent", LATEST).isEmpty());
        for (String id : versions) {
            Path file = storage.resolve("spks").resolve(id + ".spk");
            assertTrue(Files.isRegularFile(file));
            Files.writeString(index(file), "{}");
            mvc.perform(deleteVersion(id)).andExpect(status().isOk());
            assertFalse(Files.exists(file));
            assertFalse(Files.exists(index(file)));
            assertFalse(packages
                    .versionsForAdmin("qBittorrent")
                    .stream()
                    .anyMatch(item -> id.equals(item.getId())));
        }
        assertTrue(packages.versionsForAdmin("qBittorrent").isEmpty());
        assertNull(mapper.selectById("qBittorrent"));
        assertFalse(packages.advancesPublishedVersion("qBittorrent", "5.3.1-9"));
        assertFalse(packages.advancesPublishedVersion("qBittorrent", "5.3.2-1"));
        assertTrue(packages.advancesPublishedVersion("qBittorrent", "5.3.2-2"));
        assertTrue(packages.advancesPublishedVersion("other", "1.1"));
        mvc.perform(deleteVersion(other))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010044"));
        assertTrue(Files.exists(packages.file(other)));
        String same = upload("qBittorrent", "5.3.2-1", "x86_64", "");
        packages.state(same, "APPROVED", "admin");
        assertFalse(packages.publishReviewed(packages.verifyFile(same), "workflow"));
        String different = upload("qBittorrent", "5.3.2-1", "armv8", "");
        packages.state(different, "APPROVED", "admin");
        assertTrue(packages.publishReviewed(packages.verifyFile(different), "workflow"));
    }

    @Test
    void refusesToDeleteWithdrawnVersionWhileBuildOrDeviceAcceptanceIsActive() throws Exception {
        String id = published("inuse", "1.0");
        Path file = packages.file(id);
        packages.state(id, "WITHDRAWN", "admin");
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,artifact_id)
            VALUES ('build','project','','WORKSPACE','','','','RUNNING','',?)
            """,
            id);
        mvc.perform(deleteVersion(id))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010047"));
        assertTrue(Files.exists(file));
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE id='build'");
        jdbc.update("""
            INSERT INTO spk_acceptance_tasks(id,project_id,run_id,node_id,artifact_id,package_id,version,sha256,
                device_id,device_name,host,state,message,created_at,deadline,revision,policy_json,checks_json,
                device_key,identity_hash,target_count,cancel_requested)
            VALUES ('accept','project','run','node',?,'inuse','1.0','','device','nas','host','INSTALLING','',
                1,2,1,'{}','{}','key','hash',1,0)
            """,
            id);
        mvc.perform(deleteVersion(id))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010048"));
        assertTrue(Files.exists(file));
        assertEquals("WITHDRAWN", packages.find(id, false).getState());
        jdbc.update("UPDATE spk_acceptance_tasks SET state='PASSED' WHERE id='accept'");
        mvc.perform(deleteVersion(id)).andExpect(status().isOk());
        assertFalse(Files.exists(file));
        assertEquals("OUTPUT_DELETED",
            jdbc.queryForObject("SELECT state FROM spk_build_tasks WHERE id='build'",
                String.class));
    }

    @Test
    void reportsChannelRollbackAndWaitingWorkflowReferencesBeforeDeleting() throws Exception {
        String old = published("used", "1.0");
        String current = published("used", "2.0");
        Path file = packages.file(old);
        packages.state(old, "WITHDRAWN", "admin");
        jdbc.update("""
            INSERT INTO spk_devices(id,name,environment,group_name,host,fallback_host,port,username,auth_type,
                timeout_seconds,enabled,sync_minutes,revision)
            VALUES ('nas','test','TEST','','nas.local','',22,'operator','PASSWORD',10,1,30,1)
            """);
        jdbc.update("""
            INSERT INTO spk_release_subscriptions(device_id,package_id,token_hash,model,architecture,
                channel,artifact_id,sha256,previous_id,paused,actor,updated_at,revision)
            VALUES ('nas','used','hash','model','geminilake','TEST',?,'sha',?,1,'admin',0,'1')
            """,
            current,
            old);
        mvc.perform(deleteVersion(old))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010045"));
        jdbc.update("DELETE FROM spk_release_subscriptions WHERE device_id='nas'");
        jdbc.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('project','p','','WORKSPACE','','')
            """);
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES ('run','project','revision',json_array(json_object('kind','USE_SPK','value',?)),'{}','WAITING',0,0,0)
            """,
            old);
        mvc.perform(deleteVersion(old))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value("0010049"));
        assertTrue(Files.exists(file));
        jdbc.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE id='run'");
        mvc.perform(deleteVersion(old)).andExpect(status().isOk());
        assertFalse(Files.exists(file));
    }

    private MockHttpServletRequestBuilder deleteVersion(String id) {
        return delete("/api/admin/packages/{id}", id)
            .with(user("operator").roles("ADMIN"))
            .with(csrf());
    }

    private String published(String name, String version) throws Exception {
        return published(name, version, "geminilake", "");
    }

    private String published(String name,
        String version,
        String arch,
        String extra) throws Exception {
        String id = upload(name, version, arch, extra);
        packages.state(id, "APPROVED", "admin");
        packages.state(id, "PUBLISHED", "admin");
        return id;
    }

    private String upload(String name,
        String version,
        String arch,
        String extra) throws Exception {
        String info = """
        package="%s"
        version="%s"
        arch="%s"
        os_min_ver="7.0-40000"
        %s
        """.formatted(name, version, arch, extra);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
        }
        SpkArtifactDto result = packages.upload(new MockMultipartFile("file", bytes.toByteArray()));
        return result.getId();
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}

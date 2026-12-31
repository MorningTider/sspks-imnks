package com.morningtider.spk.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkLegacyEvidence;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy.Rule;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.signing.service.SpkSigningService;
import com.morningtider.spk.upstream.component.WorkflowPublication;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 使用真实 SPK 和内存数据库检查首次来源、触发方式、策略版本与管理权限。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=source-rules-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class SpkSourcePolicyTest {

    private static final String PACKAGES = "/api/admin/packages";
    private static final String PATH = PACKAGES + "/source-policy";

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private WorkflowPublication publication;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private PlatformTransactionManager transactions;

    @Resource
    private SqlSession session;

    @Resource
    private PackageStore packages;

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private DsmAcceptanceSourceService acceptance;

    @Resource
    private SpkSourceService sources;

    @Resource
    private SpkSigningService signing;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("SPK_SIGNING_MASTER_KEY", () -> "7f".repeat(32));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void settingsRequireAdminAndRejectStaleOrIncompleteRules() throws Exception {
        String body = """
        {"version":0,"allowManualUpload":false,"requireWorkflowBuild":true,"rules":[]}
        """;
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH)
                .with(user("reader"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("[]", "[{}]"))).andExpect(status().isBadRequest());
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(1))
            .andExpect(jsonPath("$.data.allowManualDraftUpload").value(false));
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isConflict());
        assertThrows(ArtifactException.class, () ->
            packages.upload(file("1.0")));
    }

    @Test
    void stableEvidenceDistinguishesFirstInstallAndCrossVersionAndKeepsOlderClientsSafe() throws Exception {
        String config = """
        {"version":0,"allowManualUpload":true,"requireWorkflowBuild":false,"rules":[],
        "releaseRules":[{"packageId":"fixture","mode":"FIRST_OR_CROSS","device":false,"business":true,"backup":true},
          {"packageId":"other","mode":"REPLAY_OR_CROSS","device":true,"business":false,"backup":false}]}
        """;
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(config.replace("FIRST_OR_CROSS", "INVALID"))).andExpect(status().isBadRequest());
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(config))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.releaseRules.length()").value(2));
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"version":1,"allowManualUpload":true,"requireWorkflowBuild":false,"rules":[]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.releaseRules.length()").value(2));
        workflow("first", "MANUAL");
        SpkArtifactDto first = build("first", file("1.0"));
        packages.state(first.getId(), "APPROVED", "admin");
        assertThrows(ArtifactException.class, () ->
            packages.state(first.getId(), "PUBLISHED", "admin"));
        report("first", first, null, true);
        packages.state(first.getId(), "PUBLISHED", "admin");
        workflow("update", "CRON");
        SpkArtifactDto next = build("update", file("2.0"));
        packages.state(next.getId(), "APPROVED", "admin");
        report("update", next, null, true);
        mvc.perform(get(PACKAGES + "/" + next.getId() + "/origins").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.releaseEvidence.scope").value("REPLAY"))
            .andExpect(jsonPath("$.data.releaseEvidence.baseline").value("1.0"))
            .andExpect(jsonPath("$.data.releaseEvidence.missing[0]").value("cross"));
        assertThrows(ArtifactException.class, () ->
            packages.state(next.getId(), "PUBLISHED", "admin"));
        report("update", next, "1.0", false);
        assertThrows(ArtifactException.class, () ->
            packages.state(next.getId(), "PUBLISHED", "admin"));
        report("update", next, "1.0", true);
        packages.state(next.getId(), "PUBLISHED", "admin");
        workflow("different", "CRON");
        SpkArtifactDto other = build("different", file("other", "4.2"));
        report("different", other, null, true);
        packages.state(other.getId(), "APPROVED", "admin");
        assertThrows(ArtifactException.class, () ->
            packages.state(other.getId(), "PUBLISHED", "admin"));
    }

    @Test
    void publishedNodeAcknowledgesLostResultButNeverPublishesAgainAfterOperatorAction() throws Exception {
        workflow("receipt", "MANUAL");
        SpkArtifactDto first = build("receipt", file("1.0"));
        packages.state(first.getId(), "APPROVED", "admin");
        report("receipt", first, null, true);
        List<String> ids = List.of(first.getId());
        List<Approval> approvals = List.of(new Approval(Approval.Mode.AUTO,
                "fixture",
                null,
                null,
                null,
                null,
                null,
                null,
                true));
        assertNull(publication.publish("run-receipt",
                "publish",
                ids,
                approvals,
                List.of()));
        assertEquals("PUBLISHED",
            packages.find(first.getId(), false).getState());
        assertEquals(1,
            jdbc.queryForObject("SELECT count(*) FROM upstream_publication_receipts",
                Integer.class));
        // 模拟服务在发布事务已提交、节点成功状态尚未落盘时中断。后续证据过期仍能核对原回执。
        jdbc.update("DELETE FROM spk_verification_reports");
        session.clearCache();
        assertNull(publication.publish("run-receipt",
                "publish",
                ids,
                approvals,
                List.of()));
        assertTrue(publication
                .publish("run-receipt",
                    "publish",
                    List.of("other"),
                    approvals,
                    List.of())
                .contains("回执"));
        packages.state(first.getId(), "UNLISTED", "admin");
        assertTrue(publication
                .publish("run-receipt", "publish", ids, approvals, List.of())
                .contains("回执"));
        assertEquals("UNLISTED",
            packages.find(first.getId(), false).getState());
        assertEquals(1,
            jdbc.queryForObject("SELECT count(*) FROM spk_publication_events WHERE new_state='PUBLISHED'",
                Integer.class));
    }

    private void report(String id,
        SpkArtifactDto artifact,
        String previous,
        boolean business) {
        String status = business ? "PASSED" : "UNCOVERED";
        String report = """
        {"schemaVersion":1,"packageId":"%s","version":"%s","sha256":"%s","status":"%s","scope":"%s","previousVersion":%s,
        "checks":[{"id":"install","status":"PASSED"},{"id":"archive","status":"PASSED"},
          {"id":"upgrade","status":"PASSED"},{"id":"process","status":"PASSED"},
          {"id":"backup","status":"PASSED"},{"id":"restart","status":"PASSED"},
          {"id":"business","status":"%s"}]}
        """.formatted(artifact.getPackageId(),
            artifact.getVersion(),
            artifact.getSha256(),
            status,
            previous == null ? "REPLAY" : "CROSS",
            previous == null ? "null" : "\"" + previous + "\"",
            status);
        jdbc.update("""
            INSERT INTO spk_verification_reports(id,project_id,run_id,artifact_id,sha256,revision,actor,created_at,status,message,ai_status,report_json)
            VALUES(lower(hex(randomblob(16))),'project',?,?,?,0,'admin',1,?,'','OFF',?)
            """,
            "run-" + id,
            artifact.getId(),
            artifact.getSha256(),
            status,
            report);
        session.clearCache();
    }

    @Test
    void legacyPolicyWithBothFlagsEnabledStillRejectsManualDrafts() throws Exception {
        jdbc.update("""
            INSERT INTO spk_source_policies(version,policy_json,changed_by,changed_at)
            VALUES (1,'{"version":1,"allowManualUpload":true,"requireWorkflowBuild":true,"rules":[]}','admin',0)
            """);
        mvc.perform(get(PATH).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value(1))
            .andExpect(jsonPath("$.data.allowManualDraftUpload").value(false));
        mvc.perform(multipart(PACKAGES)
                .file(file("1.0"))
                .with(user("admin").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.errorCode").value(ArtifactErrorCode.SPK_SOURCE_BLOCKED.getCode()));
    }

    @Test
    void draftFlagCannotOverrideDisabledUploadsOutsideWorkflowMode() throws Exception {
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"version":0,"allowManualUpload":false,"requireWorkflowBuild":false,
                     "allowManualDraftUpload":true,"rules":[]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.allowManualDraftUpload").value(false));
        assertSourceBlocked(() -> packages.upload(file("1.0"), "admin"));
    }

    @Test
    void adminCanUploadOnlyANewManualDraftWithoutReleaseOrSigningEligibility() throws Exception {
        allowManualDrafts();
        mvc.perform(get(PATH).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.allowManualUpload").value(false))
            .andExpect(jsonPath("$.data.requireWorkflowBuild").value(true))
            .andExpect(jsonPath("$.data.allowManualDraftUpload").value(true));
        MockMultipartFile upload = file("1.0");
        mvc.perform(multipart(PACKAGES)
                .file(upload)
                .with(user("reader").roles("USER"))
                .with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart(PACKAGES)
                .file(upload)
                .with(user("operator").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("DRAFT"));

        SpkArtifactDto draft = packages.versionsForAdmin("fixture").getFirst();
        String id = draft.getId();
        assertEquals(List.of("MANUAL"), draft.getSources());
        SpkOriginSnapshot first = sources.history(id).getFirst();
        assertTrue(first.initial());
        assertEquals("MANUAL", first.trigger());
        assertEquals("operator", first.reference());
        assertTrue(signing.inspect(id).sourceBlocked());
        assertSourceBlocked(() -> acceptance.select("fixture", id, true));
        assertSourceBlocked(() -> packages.state(id, "APPROVED", "operator"));
        assertSourceBlocked(() -> packages.state(id, "PUBLISHED", "operator"));
        workflow("retry", "MANUAL");
        assertSourceBlocked(() -> sources.requireAllowed(draft, "run-retry"));
        assertSourceBlocked(() -> build("retry", upload));
        assertSourceBlocked(() -> packages.upload(upload, "operator"));
        assertEquals(List.of(first), sources.history(id));
        assertEquals("DRAFT", packages.find(id, false).getState());
    }

    @Test
    void closingManualDraftsStopsNewUploadsWithoutChangingEarlierEvidence() throws Exception {
        allowManualDrafts();
        SpkArtifactDto draft = packages.upload(file("example-extra", "8.2-1"),
            "operator");
        List<SpkOriginSnapshot> history = sources.history(draft.getId());
        SpkSourcePolicy current = sources.current();
        sources.save(new SpkSourcePolicy(current.version(),
                false,
                true,
                current.rules(),
                false,
                false),
            "admin");
        // 测试用例整体运行在事务内，使用保存点单独回滚第二次入库。
        TransactionTemplate attempt = new TransactionTemplate(transactions);
        attempt.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        try (PreparedSpk next = packages.prepare(file("example-extra", "8.2-2"),
                null)) {
            assertSourceBlocked(() ->
                attempt.execute(status ->
                    packages.storePrepared(next,
                        SpkOriginInput.manual("operator"))));
        }
        assertSourceBlocked(() -> sources.requireAllowed(draft, null));
        assertEquals(history, sources.history(draft.getId()));
        assertEquals(1, packages.versionsForAdmin("example-extra").size());
    }

    @Test
    void signingSkipsOnlyRestrictedManualDraftsAndRejectsResigning() throws Exception {
        allowManualDrafts();
        String certId = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        SpkArtifactDto draft = packages.upload(file("1.0"), "admin");
        assertEquals("DRAFT", draft.getState());
        assertEquals(1, signing.overview().unsignedCount());
        assertFalse(signing.available(draft));
        assertSourceBlocked(() ->
            signing.sign(packages.verifyUnsignedFile(draft.getId()),
                "admin",
                certId,
                draft.getSha256(),
                true));
        workflow("job", "MANUAL");
        SpkArtifactDto built = build("job", file("2.0"));
        assertTrue(signing.available(built));
        assertEquals(1, signing.overview().validCount());
    }

    @Test
    void manualDraftExceptionRespectsPackageRulesAndExistingWorkflowOrigins() throws Exception {
        allowManualDrafts();
        workflow("job", "MANUAL");
        MockMultipartFile upload = file("2.0");
        SpkArtifactDto built = build("job", upload);
        List<SpkOriginSnapshot> original = sources.history(built.getId());
        assertSourceBlocked(() -> packages.upload(upload, "admin"));
        assertEquals(original, sources.history(built.getId()));
        publish(built);
        assertSourceBlocked(() ->
            packages.upload(file("reserved", "1.0"), "admin"));
    }

    @Test
    void manualDraftExceptionExcludesCatalogImportsUpstreamAssetsAndStandaloneBuilds() throws Exception {
        allowManualDrafts();
        workflow("job", "MANUAL");
        workflow("standalone", "MANUAL");
        jdbc.update("DELETE FROM upstream_workflow_runs WHERE id='run-standalone'");
        SpkArtifactDto draft = new SpkArtifactDto();
        draft.setId("pending");
        draft.setPackageId("fixture");
        draft.setState("DRAFT");
        for (SpkOriginInput input : List.of(new SpkOriginInput("EXTERNAL",
                "LOCAL_UPLOAD",
                null,
                null,
                null,
                "catalog"),
            SpkOriginInput.external(null, false, "catalog"),
            SpkOriginInput.upstream("project", "run-job", "release.spk"),
            SpkOriginInput.build("standalone"),
            new SpkOriginInput("MANUAL",
                "LOCAL_UPLOAD",
                null,
                null,
                null,
                "admin"))) {
            assertSourceBlocked(() -> sources.record(draft, input, true));
        }
        draft.setState("APPROVED");
        assertSourceBlocked(() ->
            sources.record(draft, SpkOriginInput.manual("admin"), true));
    }

    @Test
    void manualAndScheduledWorkerResultsAreBuildsEvenAfterHistoryRemoval() throws Exception {
        workflow("a", "MANUAL");
        workflow("b", "CRON");
        sources.save(new SpkSourcePolicy(0L,
                false,
                true,
                List.of(new Rule("project", "fixture", "approved", List.of("BUILD")))),
            "admin");
        SpkArtifactDto first = build("a", file("1.0"));
        SpkArtifactDto second = build("b", file("2.0"));
        assertEquals("MANUAL",
            sources.history(first.getId()).getFirst().trigger());
        assertEquals("CRON",
            sources.history(second.getId()).getFirst().trigger());
        jdbc.update("DELETE FROM upstream_workflow_runs");
        jdbc.update("DELETE FROM spk_build_tasks");
        assertEquals(List.of("BUILD"),
            packages.adminArtifact(first.getId()).getSources());
        publish(first);
        publish(second);
        assertTrue(packages.reservedPackageIds().contains("fixture"));
        assertThrows(ArtifactException.class, () ->
            packages.upload(file("3.0")));
    }

    @Test
    void identicalBytesDoNotChangePublishedOriginOrManualFilter() throws Exception {
        workflow("job", "MANUAL");
        MockMultipartFile upload = file("1.0");
        SpkArtifactDto built = build("job", upload);
        assertEquals(built.getId(), packages.upload(upload).getId());
        List<SpkOriginSnapshot> events = sources.history(built.getId());
        assertEquals(2, events.size());
        assertEquals("BUILD", events.getFirst().kind());
        assertTrue(events.getFirst().initial());
        assertFalse(events.getLast().initial());
        assertEquals("MANUAL", events.getLast().kind());
        assertEquals(0,
            jdbc.queryForObject("SELECT manual_upload FROM spk_artifacts WHERE id=?",
                Integer.class,
                built.getId()));
        mvc.perform(get("/api/admin/packages/" + built.getId() + "/origins").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.known").value(true))
            .andExpect(jsonPath("$.data.legacyEvidence").doesNotExist())
            .andExpect(jsonPath("$.data.events[0].taskId").value("job"));
    }

    @Test
    void legacyBuildIsTraceableOnlyWhileLinkedAndCannotQualifyForRestrictedRelease() throws Exception {
        workflow("job", "CRON");
        workflow("prior", "MANUAL");
        SpkArtifactDto item = build("job", file("1.0"));
        jdbc.update("UPDATE spk_build_tasks SET artifact_id=?, queued_at=CASE id WHEN 'prior' THEN '1' ELSE '2' END",
            item.getId());
        assertNull(packages.adminArtifact(item.getId()).getLegacyEvidence());
        jdbc.update("DELETE FROM spk_artifact_origins");
        session.clearCache();
        SpkArtifactDto listed = packages
            .pageForAdmin(1, 10, "", false, "fixture", "", "", false)
            .items()
            .getFirst();
        assertEquals(List.of("UNKNOWN"), listed.getSources());
        assertEquals(new SpkLegacyEvidence(false, "job", "abc"),
            listed.getLegacyEvidence());
        assertEquals(0,
            packages
                .pageForAdmin(1, 10, "", false, "fixture", "", "", true)
                .total());
        mvc.perform(get("/api/admin/packages/" + item.getId()).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sources[0]").value("UNKNOWN"))
            .andExpect(jsonPath("$.data.legacy_evidence.taskId").value("job"));
        mvc.perform(get("/api/admin/packages/" + item.getId() + "/origins").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.known").value(false))
            .andExpect(jsonPath("$.data.events").isEmpty())
            .andExpect(jsonPath("$.data.legacyEvidence.taskId").value("job"))
            .andExpect(jsonPath("$.data.legacyEvidence.commitSha").value("abc"));
        sources.save(new SpkSourcePolicy(0L, true, true, List.of()), "admin");
        assertThrows(ArtifactException.class, () ->
            sources.requireAllowed(listed, "run-job"));
        assertTrue(sources.history(item.getId()).isEmpty());
        jdbc.update("UPDATE spk_build_tasks SET state='FAILED' WHERE id='job'");
        assertEquals("prior",
            packages.listForAdmin().getFirst().getLegacyEvidence().taskId());
        jdbc.update("UPDATE spk_build_tasks SET artifact_id=NULL WHERE id='prior'");
        session.clearCache();
        assertNull(packages.adminArtifact(item.getId()).getLegacyEvidence());
    }

    @Test
    void legacyManualMarkerRemainsVisibleAlongsideALaterBuild() throws Exception {
        workflow("job", "MANUAL");
        SpkArtifactDto item = packages.upload(file("1.0"));
        jdbc.update("UPDATE spk_build_tasks SET artifact_id=?", item.getId());
        assertNull(packages.adminArtifact(item.getId()).getLegacyEvidence());
        jdbc.update("DELETE FROM spk_artifact_origins");
        session.clearCache();
        SpkArtifactDto listed = packages
            .pageForAdmin(1, 10, "", false, "fixture", "", "", true)
            .items()
            .getFirst();
        assertEquals(List.of("UNKNOWN"), listed.getSources());
        assertEquals(new SpkLegacyEvidence(true, "job", "abc"),
            listed.getLegacyEvidence());
        jdbc.update("UPDATE spk_build_tasks SET artifact_id=NULL");
        session.clearCache();
        assertEquals(new SpkLegacyEvidence(true, null, null),
            packages.versionsForAdmin("fixture").getFirst().getLegacyEvidence());
    }

    @Test
    void manualArtifactCannotBePromotedByReuploadOrSelectingItInRestrictedWorkflow() throws Exception {
        workflow("job", "MANUAL");
        MockMultipartFile upload = file("1.0");
        SpkArtifactDto item = packages.upload(upload);
        build("job", upload);
        assertEquals(List.of("MANUAL"),
            packages.adminArtifact(item.getId()).getSources());
        sources.save(new SpkSourcePolicy(0L,
                true,
                false,
                List.of(new Rule("project", null, null, List.of("BUILD")))),
            "admin");
        assertThrows(ArtifactException.class, () ->
            sources.requireAllowed(item, "run-job"));
        sources.save(new SpkSourcePolicy(1L,
                true,
                false,
                List.of(new Rule("project", "fixture", null, List.of("BUILD")))),
            "admin");
        assertThrows(ArtifactException.class, () -> build("job", upload));
        assertThrows(ArtifactException.class, () ->
            packages.state(item.getId(), "APPROVED", "admin"));
    }

    @Test
    void catalogUploadAndAutomaticImportCannotBypassPolicyAndMissingEvidenceIsNotInferred() throws Exception {
        SpkArtifactDto item = packages.upload(file("1.0"));
        jdbc.update("DELETE FROM spk_artifact_origins");
        assertEquals(List.of("UNKNOWN"),
            packages.adminArtifact(item.getId()).getSources());
        sources.save(new SpkSourcePolicy(0L, false, false, List.of()), "admin");
        assertThrows(ArtifactException.class, () ->
            sources.requireAllowed(item, null));
        assertThrows(ArtifactException.class, () ->
            sources.record(item,
                new SpkOriginInput("EXTERNAL",
                    "LOCAL_UPLOAD",
                    null,
                    null,
                    null,
                    "catalog"),
                true));
        sources.save(new SpkSourcePolicy(1L, false, true, List.of()), "admin");
        assertThrows(ArtifactException.class, () ->
            sources.record(item,
                SpkOriginInput.external(null, true, "catalog"),
                true));
    }

    @Test
    void publicationAndRollbackRecheckPolicyEvenForAlreadyPublishedTargets() throws Exception {
        SpkArtifactDto old = packages.upload(file("1.0"));
        publish(old);
        publish(packages.upload(file("2.0")));
        sources.save(new SpkSourcePolicy(0L, false, true, List.of()), "admin");
        assertThrows(ArtifactException.class, () ->
            packages.publishReviewed(packages.verifyFile(old.getId()), "admin"));
        assertThrows(ArtifactException.class, () ->
            repository.rollback("7.4-90080",
                "fixture",
                old.getId(),
                "2.0",
                "admin"));
        assertEquals(2, packages.publishedVersions("fixture").size());
        packages.state(old.getId(), "UNLISTED", "admin");
        assertThrows(ArtifactException.class, () ->
            packages.state(old.getId(), "PUBLISHED", "admin"));
    }

    @Test
    void gateOnAnotherDraftDoesNotChangeThisBuildsReleaseRules() throws Exception {
        workflow("separate", "MANUAL");
        jdbc.update("""
            UPDATE upstream_workflow_runs SET build_id='separate',steps_json='[
                {"id":"node","kind":"BUILD_SPK","after":[]},
                {"id":"other","kind":"BUILD_SPK","after":[]},
                {"id":"verify","kind":"VERIFY_SPK","after":["other"]},
                {"id":"nas","kind":"DEVICE_ACCEPTANCE","after":["verify"],"input":"verify"}
            ]' WHERE id='run-separate'
            """);
        SpkArtifactDto draft = build("separate", file("5.0"));
        publish(draft);
        assertEquals("PUBLISHED",
            packages.find(draft.getId(), false).getState());
    }

    @Test
    void gatedBuildCannotPublishBeforeItsFirstPollOrByDeletingRunHistory() throws Exception {
        workflow("bound", "MANUAL");
        jdbc.update("""
            UPDATE upstream_workflow_runs SET steps_json='[
                {"id":"node","kind":"BUILD_SPK","after":[]},
                {"id":"verify","kind":"VERIFY_SPK","after":["node"]},
                {"id":"nas","kind":"DEVICE_ACCEPTANCE","after":["verify"],"input":"verify"}
            ]' WHERE id='run-bound'
            """);
        MockMultipartFile input = file("5.0");
        SpkArtifactDto draft = build("bound", input);
        assertThrows(ArtifactException.class, () ->
            packages.state(draft.getId(), "APPROVED", "admin"));
        jdbc.update("DELETE FROM upstream_workflow_runs WHERE id='run-bound'");
        assertThrows(ArtifactException.class, () ->
            packages.state(draft.getId(), "APPROVED", "admin"));
        workflow("another", "MANUAL");
        build("another", input);
        assertThrows(ArtifactException.class, () ->
            packages.approveFromWorkflow(draft.getId(), "admin", "run-another"));
        assertEquals("DRAFT", packages.find(draft.getId(), false).getState());
    }

    private void allowManualDrafts() throws Exception {
        mvc.perform(put(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"version":0,"allowManualUpload":false,"requireWorkflowBuild":true,"allowManualDraftUpload":true,
                     "rules":[{"packageId":"reserved","projectId":"project","revision":"approved","kinds":["EXTERNAL"]}]}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.allowManualDraftUpload").value(true));
    }

    private void assertSourceBlocked(Executable action) {
        ArtifactException error = assertThrows(ArtifactException.class, action);
        assertEquals(ArtifactErrorCode.SPK_SOURCE_BLOCKED.getCode(),
            error.getErrorCode());
    }

    private void publish(SpkArtifactDto item) {
        packages.state(item.getId(), "APPROVED", "admin");
        packages.state(item.getId(), "PUBLISHED", "admin");
    }

    private void workflow(String id, String trigger) {
        jdbc.update("""
            INSERT OR IGNORE INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('project','fixture','https://example.invalid/demo','TAG','v1','main')
            """);
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES (?,'project','approved','[]',?,'WAITING',1,0,0)
            """,
            "run-" + id,
            "{\"entry\":{\"trigger\":\"" + trigger + "\"}}");
        jdbc.update("INSERT INTO upstream_workflow_runtime(run_id,nodes_json) VALUES (?,?)",
            "run-" + id,
            "{\"node\":{\"buildId\":\"" + id + "\"}}");
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES (?,'project','https://example.invalid/demo','TAG','v1','abc','image','SUCCEEDED','now')
            """,
            id);
    }

    private SpkArtifactDto build(String taskId,
        MockMultipartFile file) throws Exception {
        try (PreparedSpk prepared = packages.prepare(file, null)) {
            return packages.storePrepared(prepared,
                SpkOriginInput.build(taskId));
        }
    }

    private MockMultipartFile file(String version) throws IOException {
        return file("fixture", version);
    }

    private MockMultipartFile file(String packageId,
        String version) throws IOException {
        String info = """
        package="%s"
        version="%s"
        arch="geminilake"
        os_min_ver="7.0-40000"
        """.formatted(packageId, version);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
        }
        return new MockMultipartFile("file", bytes.toByteArray());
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

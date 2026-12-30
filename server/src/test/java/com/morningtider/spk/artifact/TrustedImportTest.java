package com.morningtider.spk.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy.Rule;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.signing.service.SpkSigningService;
import com.morningtider.spk.verification.dto.VerificationDto.Check;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 在隔离的 SQLite 库中通过 HTTP 复核真实上传、审批和独立签发。仅模拟耗时的验收工具，不访问 NAS。
 */
@SpringBootTest(properties = {
        "platform.admin-password=trusted-import-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
class TrustedImportTest {

    private static final String SOURCE =
        "https://downloads.example.org/releases/2.0";
    private static final String MODEL = DsmTarget.DEFAULT.unique();
    private static final String ARCH = DsmTarget.DEFAULT.arch();
    private static final String FIRMWARE = DsmTarget.LEGACY_FIRMWARE;

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate db;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkSourceService sources;

    @Resource
    private SpkSigningService signing;

    @MockitoBean
    private VerificationService verification;

    private SpkArtifactDto draft;
    private String path;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("SPK_SIGNING_MASTER_KEY", () -> "7f".repeat(32));
        config.add("platform.storage", () ->
            storage.resolve("spks").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void prepare() throws Exception {
        when(verification.importPolicyFingerprint()).thenReturn("ab".repeat(32));
        policy(true, List.of());
        if (!signing.enabled()) {
            signing.initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId());
        }
        long now = System.currentTimeMillis();
        db.update("DELETE FROM spk_devices WHERE id='trusted-test'");
        db.update("""
            INSERT INTO spk_devices (id,name,environment,group_name,host,fallback_host,port,username,auth_type,
                timeout_seconds,enabled,sync_minutes,last_attempt_at,last_sync_at,revision,snapshot_json)
            VALUES ('trusted-test','fixture','TEST','','test.invalid','',22,'test','PASSWORD',10,1,0,?,?,0,?)
            """,
            now,
            now,
            json
                .createObjectNode()
                .put("model", MODEL)
                .put("architecture", ARCH)
                .put("dsmVersion", FIRMWARE)
                .toString());
        draft = packages.upload(file("fixture-" + UUID.randomUUID(), ARCH),
            "uploader");
        path = endpoint(draft);
    }

    @Test
    void requiresAdminCsrfAndExplicitPermission() throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("reader"))).andExpect(status().isForbidden());
        mvc.perform(post(path + "/verify")
                .with(user("reader"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(request().toString())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/verify")
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(request().toString())).andExpect(status().isForbidden());
        policy(false, List.of());
        assertFalse(read().path("enabled").asBoolean());
        postAction("/verify", request()).andExpect(status().isForbidden());
        policy(true,
            List.of(new Rule("controlled",
                    draft.getPackageId(),
                    null,
                    List.of("BUILD"))));
        assertFalse(read().path("eligible").asBoolean());
        postAction("/verify", request()).andExpect(status().isForbidden());
        verify(verification, never()).verifyImport(any());
    }

    @Test
    void rejectsInvalidSourceDigestAndUnobservedDeviceBeforeScheduling() throws Exception {
        JsonNode view = read();
        assertTrue(view.path("enabled").asBoolean());
        assertTrue(view.path("eligible").asBoolean());
        assertEquals(MODEL, view.at("/targets/0/model").asText());
        assertEquals(ARCH, view.at("/targets/0/arch").asText());
        assertEquals(FIRMWARE, view.at("/targets/0/firmware").asText());
        for (String invalid : List.of("http://downloads.example.org/file",
            "https://user@downloads.example.org/file",
            SOURCE + "?id=1",
            SOURCE + "#fragment",
            "")) {
            postAction("/verify", request().put("source", invalid)).andExpect(status().isBadRequest());
        }
        postAction("/verify", request().put("confirmed", false)).andExpect(status().isBadRequest());
        postAction("/verify", request().put("sha256", "abcd")).andExpect(status().isBadRequest());
        postAction("/verify", request().put("sha256", "00".repeat(32)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorCode").value(ArtifactErrorCode.TRUSTED_IMPORT_DIGEST.getCode()));
        postAction("/verify", request().put("firmware", "7.2-64570")).andExpect(status().isConflict());
        assertTrue(read().path("history").isEmpty());
        verify(verification, never()).verifyImport(any());
    }

    @Test
    void authorizesOneFileOnlyAndStillRequiresSeparateSigningAndRelease() throws Exception {
        List<SpkOriginSnapshot> origin = sources.history(draft.getId());
        String cert = signing.overview().activeCertificateId();
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
        JsonNode reviewed = run("CROSS", "PASSED", "VERIFIED");
        assertEquals(SOURCE, reviewed.path("source").asText());
        assertEquals(draft.getSha256(), reviewed.path("sha256").asText());
        assertEquals(MODEL, reviewed.path("model").asText());
        assertEquals("operator", reviewed.path("actor").asText());
        assertThrows(ArtifactException.class, () -> sign(cert));
        ObjectNode decision = decision(reviewed);
        postAction("/approve",
            decision.deepCopy().put("confirmed", false)).andExpect(status().isBadRequest());
        JsonNode approved = response(postAction("/approve", decision)).path("current");
        assertEquals("APPROVED", approved.path("status").asText());
        assertEquals("reviewer", approved.path("reviewer").asText());
        assertFalse(signing.available(draft));
        assertTrue(signing.inspect(draft.getId()).canSign());
        assertEquals("DRAFT", packages.find(draft.getId(), false).getState());
        assertThrows(ArtifactException.class, () ->
            packages.file(draft.getId()));
        assertThrows(ArtifactException.class, () ->
            sources.requireOriginAllowed(draft, "another-run"));
        SpkArtifactDto other = packages.upload(file("another-" + UUID.randomUUID(), "noarch"),
            "operator");
        assertTrue(signing.inspect(other.getId()).sourceBlocked());
        mvc.perform(post(endpoint(other) + "/approve")
                .with(user("reviewer").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(decision.toString())).andExpect(status().is4xxClientError());
        sign(cert);
        assertTrue(signing.available(draft));
        assertEquals(origin, sources.history(draft.getId()));
        sources.requireAllowed(draft, null);
        assertThrows(ArtifactException.class, () ->
            sources.requireOriginal(draft));
        assertTrue(packages.publishedVersions(draft.getPackageId()).isEmpty());
        JsonNode revoked = response(postAction("/revoke", decision)).path("current");
        assertEquals("REVOKED", revoked.path("status").asText());
        assertEquals("reviewer", revoked.path("revokedBy").asText());
        assertThrows(ArtifactException.class, () ->
            sources.requireAllowed(draft, null));
        assertThrows(ArtifactException.class, () ->
            packages.state(draft.getId(), "APPROVED", "reviewer"));
        postAction("/approve", decision).andExpect(status().isConflict());
    }

    @Test
    void legacyMarkerAllowsReviewWithoutRewritingHistoryOrRevokingAPublishedFile() throws Exception {
        db.update("DELETE FROM spk_artifact_origins WHERE artifact_id=?",
            draft.getId());
        assertTrue(packages
                .adminArtifact(draft.getId())
                .getLegacyEvidence()
                .manualUpload());
        assertTrue(read().path("eligible").asBoolean());
        ObjectNode approval = decision(run("REPLAY", "PASSED", "VERIFIED"));
        postAction("/approve", approval).andExpect(status().isOk());
        postAction("/approve", approval).andExpect(status().isConflict());
        sign(signing.overview().activeCertificateId());
        packages.state(draft.getId(), "APPROVED", "reviewer");
        packages.state(draft.getId(), "PUBLISHED", "reviewer");
        postAction("/revoke", approval).andExpect(status().isConflict());
        assertTrue(Files.isRegularFile(packages.file(draft.getId())));
        packages.state(draft.getId(), "UNLISTED", "reviewer");
        postAction("/revoke", approval).andExpect(status().isOk());
        assertThrows(ArtifactException.class, () ->
            packages.state(draft.getId(), "PUBLISHED", "reviewer"));
        assertTrue(sources.history(draft.getId()).isEmpty());
    }

    @Test
    void otherOriginsAndUnattributedUploadsRemainIneligible() throws Exception {
        db.update("UPDATE spk_artifact_origins SET kind='EXTERNAL',trigger_kind='LOCAL_UPLOAD' WHERE artifact_id=?",
            draft.getId());
        assertFalse(read().path("eligible").asBoolean());
        postAction("/verify", request()).andExpect(status().isForbidden());
        db.update("DELETE FROM spk_artifact_origins WHERE artifact_id=?",
            draft.getId());
        db.update("UPDATE spk_artifacts SET manual_upload=0 WHERE id=?",
            draft.getId());
        assertFalse(read().path("eligible").asBoolean());
        postAction("/verify", request()).andExpect(status().isForbidden());
        verify(verification, never()).verifyImport(any());
    }

    @ParameterizedTest
    @CsvSource({ "REPLAY,FAILED", "REPLAY,UNCOVERED", "STATIC,PASSED" })
    void incompleteOrFailedEvidenceCannotBeApproved(String scope,
        String outcome) throws Exception {
        JsonNode failed = run(scope, outcome, "FAILED");
        assertFalse(failed.path("message").asText().isBlank());
        assertFalse(failed.path("checks").isEmpty());
        postAction("/approve", decision(failed)).andExpect(status().isConflict());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
    }

    @Test
    void retriesAfterToolFailureCannotReplayOlderReview() throws Exception {
        when(verification.verifyImport(any()))
            .thenThrow(new VerificationException(VerificationErrorCode.TOOL))
            .thenAnswer(call ->
                report(call.getArgument(0), "REPLAY", "PASSED"));
        postAction("/verify", request()).andExpect(status().isOk());
        ObjectNode old = decision(finished("FAILED"));
        postAction("/verify", request()).andExpect(status().isOk());
        ObjectNode latest = decision(finished("VERIFIED"));
        assertEquals(2, read().path("history").size());
        postAction("/approve", old).andExpect(status().isConflict());
        postAction("/approve", latest).andExpect(status().isOk());
        postAction("/revoke", old).andExpect(status().isConflict());
        postAction("/revoke", latest).andExpect(status().isOk());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
        postAction("/approve", latest).andExpect(status().isConflict());
    }

    @Test
    void runningVerificationExcludesConcurrentSubmissionsAndPrematureApproval() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        when(verification.verifyImport(any())).thenAnswer(call -> {
            entered.countDown();
            if (!resume.await(5, TimeUnit.SECONDS)) throw new VerificationException(VerificationErrorCode.TOOL);
            return report(call.getArgument(0), "REPLAY", "PASSED");
        });
        try {
            JsonNode current = response(postAction("/verify", request())).path("current");
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals("RUNNING", current.path("status").asText());
            postAction("/verify", request()).andExpect(status().isConflict());
            postAction("/approve", decision(current)).andExpect(status().isConflict());
        } finally {
            resume.countDown();
        }
        finished("VERIFIED");
        verify(verification).verifyImport(new Target(packages.verifyUnsignedFile(draft.getId()).file(),
                draft.getId(),
                draft.getSha256(),
                draft.getPackageId(),
                draft.getVersion()));
    }

    @Test
    void changingRulesInvalidatesUnapprovedEvidence() throws Exception {
        ObjectNode approval = decision(run("REPLAY", "PASSED", "VERIFIED"));
        when(verification.importPolicyFingerprint()).thenReturn("cd".repeat(32));
        postAction("/approve", approval).andExpect(status().isConflict());
        assertEquals("STALE", read().at("/current/status").asText());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
    }

    @Test
    void abandonedRunningRecordDoesNotBlockAReplacementOrAllowLateApproval() throws Exception {
        ObjectNode old = decision(run("REPLAY", "PASSED", "VERIFIED"));
        db.update("""
            UPDATE spk_trusted_imports SET status='RUNNING',created_at=0,scope=NULL,checks_json='[]'
            WHERE id=?
            """,
            old.path("reviewId").asText());
        postAction("/verify", request()).andExpect(status().isOk());
        ObjectNode replacement = decision(finished("VERIFIED"));
        postAction("/approve", old).andExpect(status().isConflict());
        postAction("/approve", replacement).andExpect(status().isOk());
        when(verification.importPolicyFingerprint()).thenReturn("cd".repeat(32));
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
    }

    @Test
    void closingExceptionPreventsSigningAndDoesNotReviveOldApproval() throws Exception {
        ObjectNode approval = decision(run("REPLAY", "PASSED", "VERIFIED"));
        postAction("/approve", approval).andExpect(status().isOk());
        String cert = signing.overview().activeCertificateId();
        policy(false, List.of());
        assertThrows(ArtifactException.class, () -> sign(cert));
        policy(true, List.of());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
        postAction("/approve", approval).andExpect(status().isConflict());
    }

    @Test
    void expiredTargetCannotAuthorizeReview() throws Exception {
        ObjectNode approval = decision(run("REPLAY", "PASSED", "VERIFIED"));
        db.update("UPDATE spk_devices SET last_sync_at=0 WHERE id='trusted-test'");
        assertTrue(read().path("targets").isEmpty());
        postAction("/approve", approval).andExpect(status().isConflict());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
    }

    @Test
    void changedBytesPreventApproval() throws Exception {
        ObjectNode approval = decision(run("REPLAY", "PASSED", "VERIFIED"));
        Files.writeString(packages.verifyUnsignedFile(draft.getId()).file(),
            "changed");
        postAction("/approve", approval).andExpect(status().isConflict());
        assertTrue(signing.inspect(draft.getId()).sourceBlocked());
    }

    private void policy(boolean enabled, List<Rule> rules) {
        sources.save(new SpkSourcePolicy(sources.current().version(),
                false,
                true,
                rules,
                true,
                enabled),
            "admin");
    }

    private String endpoint(SpkArtifactDto item) {
        return "/api/admin/packages/" + item.getId() + "/trusted-import";
    }

    private void sign(String cert) {
        signing.sign(packages.verifyUnsignedFile(draft.getId()),
            "reviewer",
            cert,
            draft.getSha256(),
            true);
    }

    private ObjectNode request() {
        return json
            .createObjectNode()
            .put("source", SOURCE)
            .put("sha256", draft.getSha256())
            .put("model", MODEL)
            .put("arch", ARCH)
            .put("firmware", FIRMWARE)
            .put("confirmed", true);
    }

    private ObjectNode decision(JsonNode review) {
        return json
            .createObjectNode()
            .put("reviewId", review.path("id").asText())
            .put("confirmed", true);
    }

    private ResultActions postAction(String action,
        ObjectNode body) throws Exception {
        String actor = "/verify".equals(action) ? "operator" : "reviewer";
        return mvc.perform(post(path + action)
                .with(user(actor).roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.toString()));
    }

    private JsonNode read() throws Exception {
        return response(mvc.perform(get(path).with(user("admin").roles("ADMIN"))));
    }

    private JsonNode response(ResultActions result) throws Exception {
        return json
            .readTree(result
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private JsonNode run(String scope,
        String outcome,
        String expected) throws Exception {
        when(verification.verifyImport(any())).thenAnswer(call ->
            report(call.getArgument(0), scope, outcome));
        postAction("/verify", request()).andExpect(status().isOk());
        return finished(expected);
    }

    private JsonNode finished(String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        JsonNode review;
        do {
            review = read().path("current");
            if (!"RUNNING".equals(review.path("status").asText())) break;
            TimeUnit.MILLISECONDS.sleep(20);
        } while (System.nanoTime() < deadline);
        assertEquals(expected,
            review.path("status").asText(),
            review::toString);
        return review;
    }

    private Findings report(Target target, String scope, String outcome) {
        return new Findings(1,
            target.packageId(),
            target.version(),
            target.sha256(),
            "CROSS".equals(scope) ? "1.0" : null,
            scope,
            outcome,
            "ff".repeat(32),
            List.of(),
            List.of(),
            List.of(new Check("archive", "PASSED", "ok"),
                new Check("process", "PASSED", "ok"),
                new Check("upgrade", "PASSED", "ok"),
                new Check("restart", "PASSED", "ok"),
                new Check("backup", outcome, "fixture")),
            List.of(),
            json.createObjectNode());
    }

    private MockMultipartFile file(String packageId,
        String arch) throws IOException {
        String info = """
        package="%s"
        version="2.0"
        arch="%s"
        os_min_ver="7.0-40000"
        """.formatted(packageId, arch);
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

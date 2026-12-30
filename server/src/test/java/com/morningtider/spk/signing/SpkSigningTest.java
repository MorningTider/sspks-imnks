package com.morningtider.spk.signing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.exception.SigningErrorCode;
import com.morningtider.spk.signing.exception.SigningException;
import com.morningtider.spk.signing.mapper.SigningMapper;
import com.morningtider.spk.signing.service.SpkSigningService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 使用 JDK 实际生成临时证书和独立密钥，在隔离 SQLite 和文件目录中验证完整策略。
 */
@SpringBootTest(properties = {
        "platform.admin-password=temporary-signing-password",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@Transactional
@AutoConfigureMockMvc
class SpkSigningTest {

    private static final String ROOT = "/api/admin/signing";
    private static final String MASTER = "7f".repeat(32);

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + temp.resolve("sign.db"));
        config.add("platform.storage", () -> temp.resolve("files").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            temp.resolve("deps").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            temp.resolve("images").toString());
        config.add("SPK_SIGNING_MASTER_KEY", () -> MASTER);
    }

    @Resource
    private SqlSession sql;

    @Resource
    private JdbcTemplate db;

    // 人为篡改数据库绕开 MyBatis，同一事务内重新查询前清空旧投影。
    private void mutate(String statement, Object... params) {
        db.update(statement, params);
        sql.clearCache();
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private SpkSigningService signing;

    @Resource
    private SigningMapper records;

    @Resource
    private PackageStore store;

    @Resource
    private SpkSourceService sources;

    private SpkArtifactDto fixture(String version) throws Exception {
        String id = UUID.randomUUID().toString();
        byte[] bytes = ("test package " + version).getBytes(StandardCharsets.UTF_8);
        Files.write(temp.resolve("files").resolve(id + ".spk"), bytes);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        db.update("""
            INSERT INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at)
            VALUES(?,'sample',?,'x86_64','示例',?,?,'DRAFT','2026-01-01')
            """,
            id,
            version,
            hash,
            bytes.length);
        return store.find(id, false);
    }

    private JsonNode request(MockHttpServletRequestBuilder action,
        Object input,
        int status) throws Exception {
        action.with(user("admin").roles("ADMIN"));
        if (input != null) action
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(input));
        MockHttpServletResponse response = mvc
            .perform(action)
            .andReturn()
            .getResponse();
        assertEquals(status, response.getStatus(), response::getErrorMessage);
        if (status != 200) return null;
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertFalse(body.contains("PRIVATE KEY"));
        assertFalse(body.contains("ciphertext"));
        assertFalse(body.contains(MASTER));
        return json.readTree(body).path("data");
    }

    @Test
    void packagesFilterBeforePagingAndRetainEachArchitecture() throws Exception {
        String groups = ROOT + "/packages";
        String versions = groups + "/versions";
        SpkArtifactDto older = fixture("1.2-9");
        SpkArtifactDto newer = fixture("1.2-10");
        SpkArtifactDto arm = fixture("arm");
        SpkArtifactDto other = fixture("3.0-1");
        SpkArtifactDto hidden = fixture("10.0-1");
        mutate("UPDATE spk_artifacts SET created_at='2026-04-01' WHERE id=?",
            older.getId());
        mutate("UPDATE spk_artifacts SET version='1.2-9',arch='armv8' WHERE id=?",
            arm.getId());
        mutate("UPDATE spk_artifacts SET package_id='Sample',created_at='2026-02-01' WHERE id=?",
            other.getId());
        mutate("UPDATE spk_artifacts SET state='ARCHIVED' WHERE id=?",
            hidden.getId());
        signing.initialize("admin",
            true,
            true,
            signing.overview().preflight().reviewId());
        signing.signOnIngest(newer);

        JsonNode first = request(get(groups + "?size=1"), null, 200);
        assertEquals(2, first.path("total").asInt());
        JsonNode group = first.at("/items/0");
        assertEquals("sample", group.path("packageId").asText());
        assertEquals("1.2-10", group.path("latestVersion").asText());
        assertEquals(2, group.path("versionCount").asInt());
        assertEquals(2, group.path("unsignedCount").asInt());
        assertEquals(1, group.path("validCount").asInt());
        assertFalse(group.has("artifactId"));
        assertEquals("Sample",
            request(get(groups + "?size=1&page=2"), null, 200)
                .at("/items/0/packageId")
                .asText());
        JsonNode filtered = request(get(groups + "?status=UNSIGNED"),
            null,
            200).at("/items/0");
        assertEquals("1.2-9", filtered.path("latestVersion").asText());
        assertEquals(1, filtered.path("versionCount").asInt());
        assertEquals(2, filtered.path("unsignedCount").asInt());
        assertEquals(0, filtered.path("validCount").intValue());
        assertEquals(0,
            request(get(groups + "?status=INVALID"), null, 200)
                .path("items")
                .size());

        JsonNode list = request(get(versions + "?packageId=sample&size=1"),
            null,
            200);
        assertEquals(3, list.path("total").asInt());
        assertEquals(newer.getId(), list.at("/items/0/artifactId").asText());
        assertEquals("UNKNOWN", list.at("/items/0/integrity").asText());
        JsonNode last = request(get(versions + "?packageId=sample&status=UNSIGNED&size=1&page=7"),
            null,
            200);
        assertEquals(2, last.path("page").asInt());
        assertEquals(arm.getId(), last.at("/items/0/artifactId").asText());
        assertEquals(0,
            request(get(versions + "?packageId=unknown"), null, 200)
                .path("items")
                .size());
        assertEquals(4,
            request(get(ROOT + "/artifacts"), null, 200)
                .path("total")
                .asInt());
        request(get(versions + "?packageId="), null, 400);
        request(get(groups + "?status=OTHER"), null, 400);
        request(get(groups + "?size=101"), null, 400);
        for (String route : List.of(groups, versions + "?packageId=sample")) {
            assertEquals(401,
                mvc.perform(get(route)).andReturn().getResponse().getStatus());
            assertEquals(403,
                mvc
                    .perform(get(route).with(user("viewer").roles("USER")))
                    .andReturn()
                    .getResponse()
                    .getStatus());
        }
    }

    @Test
    void defaultOffAndCredentialProtection() throws Exception {
        SpkArtifactDto original = fixture("1");
        assertFalse(signing.enabled());
        assertEquals("ENVIRONMENT",
            signing.overview().masterKeySource().name());
        request(post(ROOT + "/master-key"), Map.of("confirmed", true), 409);
        assertFalse(Files.exists(temp.resolve(".sspks-signing")));
        signing.signOnIngest(original);
        assertTrue(signing.available(original));
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM spk_artifact_signatures",
                Integer.class));
        assertFalse(request(get(ROOT), null, 200).path("enabled").asBoolean());
        assertEquals(401,
            mvc.perform(get(ROOT)).andReturn().getResponse().getStatus());
        assertEquals(403,
            mvc
                .perform(get(ROOT).with(user("viewer").roles("USER")))
                .andReturn()
                .getResponse()
                .getStatus());
        assertEquals(403,
            mvc
                .perform(post(ROOT + "/initialize")
                        .with(user("writer").roles("USER"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmed\":true}"))
                .andReturn()
                .getResponse()
                .getStatus());
        request(post(ROOT + "/initialize"), null, 403);
        request(post(ROOT + "/initialize"), Map.of("confirmed", false), 400);
        assertThrows(SigningException.class, () ->
            SigningKeys.offline("").create("admin"));
        assertFalse(signing.enabled());
        String cert = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        assertNotNull(cert);
        assertThrows(SigningException.class, () ->
            signing.initialize("admin", true, true, null));
        SigningCertificateDo row = records.certificate(cert);
        byte[] sealed = records.sealed(cert);
        assertTrue(sealed.length > 48);
        assertThrows(SigningException.class, () ->
            SigningKeys.offline("a".repeat(64)).sign(row, sealed, row.der()));
        sealed[0] ^= 1;
        assertThrows(SigningException.class, () ->
            SigningKeys.offline(MASTER).sign(row, sealed, row.der()));
        assertFalse(signing.available(original));
        assertThrows(SigningException.class, () ->
            store.verifyFile(original.getId()));
    }

    @Test
    void explicitMigrationBindsMetadataAndProducesIndependentlyVerifiableManifest() throws Exception {
        SpkArtifactDto artifact = fixture("1");
        String route = ROOT + "/artifacts/" + artifact.getId();
        JsonNode state = request(post(ROOT + "/initialize"),
            Map.of("confirmed",
                true,
                "backupConfirmed",
                true,
                "reviewId",
                signing.overview().preflight().reviewId()),
            200);
        String certId = state.path("activeCertificateId").asText();
        assertEquals(1, state.path("unsignedCount").asInt());
        assertEquals(1,
            request(get(ROOT + "/artifacts?status=UNSIGNED"), null, 200)
                .path("total")
                .asInt());
        JsonNode pending = request(post(route + "/verify"), Map.of(), 200);
        assertEquals("UNSIGNED", pending.path("status").asText());
        assertEquals("MATCH", pending.path("integrity").asText());
        assertTrue(pending.path("canSign").asBoolean());
        request(post(route + "/sign"),
            Map.of("confirmed",
                true,
                "certificateId",
                certId,
                "sha256",
                "a".repeat(64)),
            409);
        Map<String, Object> issue = Map.of("confirmed",
            true,
            "certificateId",
            certId,
            "sha256",
            artifact.getSha256());
        JsonNode signed = request(post(route + "/sign"), issue, 200);
        assertEquals("VALID", signed.path("status").asText());
        assertFalse(signed.path("canSign").asBoolean());
        assertEquals("admin", signed.path("signer").asText());
        request(post(route + "/sign"), issue, 409);
        JsonNode detached = request(get(route + "/manifest"), null, 200);
        JsonNode exported = request(get(ROOT + "/certificates/" + certId),
            null,
            200);
        Path local = store.verifyFile(artifact.getId()).file();
        Path proof = temp.resolve("sample.proof.json");
        String pin = exported.path("fingerprint").asText();
        json.writerWithDefaultPrettyPrinter().writeValue(proof.toFile(),
            detached);
        assertTrue(OfflineSignatureVerifier.verify(local, proof, pin));
        assertFalse(OfflineSignatureVerifier.verify(local, proof, "a".repeat(64)));
        json.writeValue(proof.toFile(), detached.deepCopy().toString());
        assertFalse(OfflineSignatureVerifier.verify(local, proof, pin));
        json.writeValue(proof.toFile(), detached);
        assertEquals(exported.path("publicKeyPem"),
            detached.path("publicKeyPem"));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(exported
                    .path("certificatePem")
                    .asText()
                    .getBytes(StandardCharsets.US_ASCII)));
        cert.verify(cert.getPublicKey());
        assertEquals(exported.path("fingerprint").asText(),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())));
        byte[] content = detached
            .path("manifest")
            .asText()
            .getBytes(StandardCharsets.UTF_8);
        JsonNode manifest = json.readTree(content);
        assertEquals(certId, manifest.path("certificateId").asText());
        assertEquals(artifact.getSha256(), manifest.path("sha256").asText());
        assertEquals(artifact.getId(), manifest.path("artifactId").asText());
        Signature check = Signature.getInstance("Ed25519");
        check.initVerify(cert);
        check.update(content);
        byte[] signature = Base64.getDecoder().decode(detached.path("signature").asText());
        assertTrue(check.verify(signature));
        content[0] ^= 1;
        check.update(content);
        assertFalse(check.verify(signature));
        Files.writeString(temp.resolve("files").resolve(artifact.getId() + ".spk"),
            "test package X");
        assertFalse(OfflineSignatureVerifier.verify(local, proof, pin));
        assertEquals("MISMATCH",
            request(post(route + "/verify"), Map.of(), 200)
                .path("integrity")
                .asText());
        request(get(route + "/manifest"), null, 409);
        assertThrows(ArtifactException.class, () ->
            store.verifyFile(artifact.getId()));
    }

    @Test
    void rotationKeepsHistoricalVerificationUntilRevokedWithoutSilentResigning() throws Exception {
        String id = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        SpkArtifactDto first = fixture("a");
        SpkArtifactDto second = fixture("b");
        signing.signOnIngest(first);
        signing.signOnIngest(second);
        signing.signOnIngest(first);
        SpkFileVerification file = store.verifyFile(first.getId());
        signing.requireValid(file);
        byte[] original = Files.readAllBytes(file.file());
        assertThrows(SigningException.class, () ->
            signing.revoke("admin", id, "active", true));
        assertThrows(SigningException.class, () ->
            signing.rotate("admin", "stale-id", true));
        String fresh = signing.rotate("admin", id, true).activeCertificateId();
        assertNotEquals(id, fresh);
        assertNull(records.sealed(id));
        assertEquals("RETIRED", records.certificate(id).status());
        assertEquals("VALID", signing.verify(file).status());
        assertTrue(signing.inspect(first.getId()).canSign());
        signing.sign(store.verifyUnsignedFile(second.getId()),
            "review",
            fresh,
            second.getSha256(),
            true);
        assertEquals(1,
            signing.revoke("admin", id, "不再信任", true).revokedCount());
        assertTrue(signing.available(second));
        assertFalse(signing.available(first));
        SigningException failure = assertThrows(SigningException.class, () ->
            signing.requireValid(file));
        assertEquals(SigningErrorCode.REVOKED.getCode(),
            failure.getErrorCode());
        assertThrows(SigningException.class, () -> signing.signOnIngest(first));
        assertEquals("REVOKED", signing.inspect(first.getId()).status());
        assertThrows(SigningException.class, () ->
            signing.sign(file, "admin", id, first.getSha256(), true));
        assertEquals("VALID",
            signing.sign(file, "admin", fresh, first.getSha256(), true).status());
        assertEquals(4,
            db.queryForObject("SELECT COUNT(*) FROM spk_artifact_signatures",
                Integer.class));
        assertArrayEquals(original, Files.readAllBytes(file.file()));
        assertEquals(2, signing.overview().validCount());
        assertEquals(1, signing.artifacts("VALID", 2, 1).items().size());
    }

    @Test
    void tamperingAndUntrustedSourcesFailClosed() throws Exception {
        String certId = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        SpkArtifactDto artifact = fixture("stable");
        SpkArtifactDto manual = fixture("manual");
        signing.signOnIngest(artifact);
        SpkFileVerification file = store.verifyFile(artifact.getId());
        sources.save(new SpkSourcePolicy(0L, false, true, List.of()), "admin");
        assertThrows(ArtifactException.class, () ->
            signing.sign(store.verifyUnsignedFile(manual.getId()),
                "admin",
                certId,
                manual.getSha256(),
                true));
        assertFalse(signing.available(manual));
        artifact.setPackageId("forged");
        assertFalse(signing.available(artifact));
        artifact.setPackageId("sample");
        assertTrue(signing.available(artifact));
        mutate("UPDATE spk_artifacts SET arch='armv8' WHERE id=?",
            artifact.getId());
        assertFalse(signing.available(artifact));
        mutate("UPDATE spk_artifacts SET arch='x86_64' WHERE id=?",
            artifact.getId());
        assertTrue(signing.available(artifact));
        String pin = records.active().fingerprint();
        mutate("UPDATE spk_signing_certificates SET fingerprint=?",
            "a".repeat(64));
        assertFalse(signing.available(artifact));
        assertThrows(SigningException.class, () -> signing.certificate(certId));
        mutate("UPDATE spk_signing_certificates SET fingerprint=?", pin);
        assertTrue(signing.available(artifact));
        mutate("UPDATE spk_artifact_signatures SET signature='invalid'");
        assertFalse(signing.available(artifact));
        assertFalse(signing.verify(file).canSign());
        assertThrows(SigningException.class, () -> signing.requireValid(file));
        assertThrows(SigningException.class, () ->
            signing.signOnIngest(artifact));
        mutate("UPDATE spk_signing_certificates SET status='RETIRED',retired_at=created_at+1,ciphertext=NULL");
        assertTrue(signing.enabled());
        assertNull(signing.overview().activeCertificateId());
        assertThrows(SigningException.class, () ->
            signing.signOnIngest(manual));
        assertFalse(signing.available(artifact));
    }
}

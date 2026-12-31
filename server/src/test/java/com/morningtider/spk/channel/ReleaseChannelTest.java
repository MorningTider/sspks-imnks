package com.morningtider.spk.channel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.channel.component.ChannelClientIdentity;
import com.morningtider.spk.channel.service.ReleaseChannelService;
import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.repository.mapper.RepositoryRetentionMapper;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import com.morningtider.spk.signing.exception.SigningException;
import com.morningtider.spk.signing.service.SpkSigningService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用真实入库流程和隔离数据库验证发布批次、目录和下载权限。
 */
@SpringBootTest(properties = {
        "platform.admin-password=device-source-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class ReleaseChannelTest {

    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path storage;

    @Resource
    private SqlSession session;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private ObjectMapper json;

    @Resource
    private SpkSourceService policy;

    @Resource
    private SpkArtifactMapper artifacts;

    @Resource
    private RepositoryRetentionMapper retention;

    private static final String ADMIN = "/api/admin/release-channels";
    private static final String INTEL = "synology_geminilake_920+";
    private static final String ARM = "synology_rtd1619b_223";

    @Resource
    private SpkSigningService signing;

    @Resource
    private DsmAcceptanceSourceService acceptance;

    @Resource
    private ReleaseChannelService channels;

    @Resource
    private ChannelClientIdentity identity;

    @Resource
    private PackageStore packages;

    @Resource
    private MockMvc mvc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("SPK_SIGNING_MASTER_KEY", () -> "ab".repeat(32));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void signingGatesOldLinksAndSnapshotsAcrossAllLocalSources() throws Exception {
        device("alpha", INTEL, "geminilake");
        MockMultipartFile original = file("1.0-1", "x86_64");
        SpkArtifactDto old = packages.upload(original, "admin");
        String id = old.getId();
        packages.state(id, "APPROVED", "admin");
        packages.state(id, "PUBLISHED", "admin");
        String trial = first(assign("alpha", "STABLE", old));
        String lab = URI.create(acceptance.select("fixture", id, true).url()).getPath();
        String direct = spk("/", old);
        String icon = "/downloads/" + id + "/icon.png";
        SpkArtifactDto legacyDraft = packages.upload(file("1.0-2", "x86_64"),
            "admin");
        SpkFileVerification previous = packages.verifyFile(id);
        String cert = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        assertTrue(packages.list(true).isEmpty());
        assertTrue(packages.reservedPackageIds().contains("fixture"));
        assertEquals(2, packages.listForAdmin().size());
        assertThrows(SigningException.class, () ->
            packages.upload(original, "admin"));
        assertThrows(SigningException.class, () ->
            packages.state(legacyDraft.getId(), "APPROVED", "admin"));
        assertThrows(SigningException.class, () ->
            packages.publishReviewed(previous, "admin", null));
        List<String> links = List.of(direct,
            icon,
            spk(trial, old),
            spk(lab, old));
        for (String link : links)
            mvc.perform(get(link)).andExpect(status().isNotFound());
        signing.sign(packages.verifyUnsignedFile(id),
            "admin",
            cert,
            old.getSha256(),
            true);
        for (String link : links)
            mvc.perform(get(link)).andExpect(status().isOk());
        mvc.perform(get(direct)).andExpect(content().bytes(original.getBytes()));
        mvc.perform(get(icon)).andExpect(content().bytes(ICON));
        SpkArtifactDto candidate = approved("1.0-3");
        assertEquals(cert, signing.inspect(candidate.getId()).certificateId());
        SpkFileVerification approval = packages.verifyFile(candidate.getId());
        signing.rotate("admin", cert, true);
        mvc.perform(get(direct)).andExpect(status().isOk());
        SpkArtifactDto replacement = approved("2.0-1");
        packages.state(replacement.getId(), "PUBLISHED", "admin");
        signing.revoke("admin", cert, "测试撤销", true);
        assertThrows(SigningException.class, () ->
            packages.publish(approval, "admin"));
        assertThrows(SigningException.class, () -> packages.verifyFile(id));
        for (String link : links)
            mvc.perform(get(link)).andExpect(status().isNotFound());
        mvc.perform(catalog("/repository").servletPath("/repository")).andExpect(jsonPath("$.packages[0].version").value("2.0-1"));
        mvc.perform(get(spk("/", replacement)).header("Range", "bytes=0-7")).andExpect(status().isPartialContent());
    }

    @Test
    void signingFailureRollsBackTheNewPackageAndItsFile() throws Exception {
        Path directory = storage.resolve("spks");
        List<String> before = files(directory);
        String cert = signing
            .initialize("admin",
                true,
                true,
                signing.overview().preflight().reviewId())
            .activeCertificateId();
        SpkArtifactDto valid = approved("1.0-1");
        jdbc.update("UPDATE spk_signing_certificates SET ciphertext = randomblob(64) WHERE id = ?",
            cert);
        session.clearCache();
        // 已有制品只需公钥即可验签，损坏的签发密钥不能让新包无签名入库。
        packages.verifyFile(valid.getId());
        assertThrows(SigningException.class, () ->
            packages.upload(file("1.0-2", "x86_64"), "admin"));
        assertEquals(1, signing.overview().validCount());
        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertEquals(before, files(directory));
        assertTrue(packages.listForAdmin().isEmpty());
    }

    private List<String> files(Path directory) {
        String[] names = directory.toFile().list();
        if (names == null) throw new AssertionError("无法读取测试制品目录");
        return List.of(names).stream().sorted().toList();
    }

    @Test
    void damagedBytesCannotBeServedFromACachedIndexOrReplacedByDuplicateUpload() throws Exception {
        signing.initialize("admin",
            true,
            true,
            signing.overview().preflight().reviewId());
        SpkArtifactDto fallback = approved("1.0-1");
        packages.state(fallback.getId(), "PUBLISHED", "admin");
        MockMultipartFile original = file("1.0-2", "x86_64");
        SpkArtifactDto next = packages.upload(original, "admin");
        String id = next.getId();
        packages.state(id, "APPROVED", "admin");
        packages.state(id, "PUBLISHED", "admin");
        mvc.perform(catalog("/repository").servletPath("/repository")).andExpect(jsonPath("$.packages[0].version").value("1.0-2"));
        SpkFileVerification snapshot = packages.verifyFile(id);
        Path index = snapshot.file().resolveSibling(id + ".spk.dsm-v1.json");
        if (Files.exists(index)) {
            Files.setLastModifiedTime(index,
                snapshot.attributes().lastModifiedTime());
            mvc.perform(catalog("/repository").servletPath("/repository")).andExpect(jsonPath("$.packages[0].version").value("1.0-2"));
            assertEquals(snapshot.attributes().lastModifiedTime(),
                Files.getLastModifiedTime(index));
        }
        byte[] modified = original.getBytes().clone();
        modified[modified.length - 1] ^= 1;
        Files.write(snapshot.file(), modified);
        Files.setLastModifiedTime(snapshot.file(),
            snapshot.attributes().lastModifiedTime());
        assertThrows(ArtifactException.class, () ->
            packages.upload(original, "admin"));
        assertThrows(ArtifactException.class, () ->
            packages.verifyUnsignedFile(id));
        mvc.perform(get(spk("/", next)).header("Range", "bytes=0-1")).andExpect(status().isNotFound());
        mvc.perform(get("/downloads/" + id + "/icon.png")).andExpect(status().isNotFound());
        mvc.perform(catalog("/repository").servletPath("/repository")).andExpect(jsonPath("$.packages[0].version").value("1.0-1"));
    }

    @Test
    void sameModelKeepsIndependentVersionsAndOriginalDigestAcrossChannels() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", INTEL, "geminilake");
        SpkArtifactDto stable = approved("1.0-1");
        packages.state(stable.getId(), "PUBLISHED", "admin");
        SpkArtifactDto update = approved("1.0-2");
        String a = first(assign("alpha", "DEVELOPMENT", update));
        String b = first(assign("beta", "STABLE", stable));
        assertNotEquals(a, b);
        mvc.perform(catalog(a))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(header().string("Referrer-Policy", "no-referrer"))
            .andExpect(jsonPath("$.packages[0].link").value("https://repo.example" + spk(a, update)))
            .andExpect(jsonPath("$.packages[0].version").value(update.getVersion()));
        mvc.perform(catalog(b)).andExpect(jsonPath("$.packages[0].version").value(stable.getVersion()));
        mvc.perform(catalog("/repository").servletPath("/repository")).andExpect(jsonPath("$.packages[0].version").value(stable.getVersion()));
        mvc.perform(get("/downloads/" + update.getId() + ".spk")).andExpect(status().isNotFound());
        mvc.perform(get(spk(b, update))).andExpect(status().isNotFound());
        mvc.perform(get(spk(a, update)).param("arch", "geminilake", "rtd1619b")).andExpect(status().isNotFound());
        mvc.perform(get(spk(a, update)).param("build", "70123")).andExpect(status().isNotFound());
        mvc.perform(get(a + "downloads/" + update.getId() + "/icon.png")).andExpect(content().bytes(ICON));
        mvc.perform(get(spk(a, update)).header("Range", "bytes=3-6"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(header().string("ETag", "\"" + update.getSha256() + "\""));
        mvc.perform(get(a)
                .param("unique", INTEL)
                .param("arch", "geminilake")
                .param("major", "7")
                .param("minor", "2")
                .param("build", "50001")).andExpect(jsonPath("$.packages").isEmpty());
        JsonNode test = apply(assign("alpha", "TEST", update))
            .path("devices")
            .get(0);
        assertEquals(update.getSha256(),
            test.path("after").path("sha256").asText());
        assertTrue(test.path("url").isNull() || test.path("url").isMissingNode());
        assertFalse(preview(assign("alpha", "STABLE", update))
                .path("canApply")
                .asBoolean());
        packages.state(update.getId(), "PUBLISHED", "admin");
        JsonNode promoted = apply(assign("alpha", "STABLE", update))
            .path("devices")
            .get(0);
        assertEquals(update.getSha256(),
            promoted.path("after").path("sha256").asText());
        mvc.perform(get(spk(a, update))).andExpect(status().isOk());
        mvc.perform(catalog(b)).andExpect(jsonPath("$.packages[0].version").value(stable.getVersion()));
        mvc.perform(get(ADMIN)
                .param("packageId", "fixture")
                .with(user("admin").roles("ADMIN")))
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].tokenHash").doesNotExist())
            .andExpect(jsonPath("$.data[0].url").doesNotExist());
    }

    @Test
    void groupExpansionDetectsMembershipChangesAndRollbackDoesNotAffectPeers() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", INTEL, "geminilake");
        jdbc.update("UPDATE spk_devices SET group_name='qa' WHERE id='alpha'");
        SpkArtifactDto old = approved("2.0-1");
        SpkArtifactDto next = approved("2.0-2");
        ObjectNode batch = assign(null, "TEST", old);
        batch.putArray("groupNames").add("qa");
        JsonNode original = preview(batch);
        jdbc.update("UPDATE spk_devices SET group_name='qa' WHERE id='beta'");
        session.clearCache();
        mvc.perform(command("apply",
                batch
                    .deepCopy()
                    .put("fingerprint", original.path("fingerprint").asText()))).andExpect(status().isConflict());
        assertEquals(0, count());
        JsonNode both = apply(batch).path("devices");
        assertEquals(2, both.size());
        String a = path(both.get(0));
        String b = path(both.get(1));
        assertNotEquals(a, b);
        apply(batch.put("artifactId", next.getId()));
        assertEquals(0, artifacts.claimDeletion(old.getId()));
        assertEquals(0, artifacts.claimDeletion(next.getId()));
        apply(action("alpha", "PAUSE"));
        mvc.perform(catalog(a)).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(spk(a, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(b, next))).andExpect(status().isOk());
        apply(action("alpha", "RESUME"));
        apply(action("alpha", "ROLLBACK"));
        mvc.perform(get(spk(a, old))).andExpect(status().isOk());
        mvc.perform(get(spk(a, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(b, next))).andExpect(status().isOk());
        String fresh = first(action("beta", "ROTATE"));
        mvc.perform(get(spk(b, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(fresh, next))).andExpect(status().isOk());
        apply(action("beta", "REVOKE"));
        mvc.perform(get(spk(fresh, next))).andExpect(status().isNotFound());
        jdbc.update("UPDATE spk_devices SET group_name='outside' WHERE id='alpha'");
        events.publishEvent(new DeviceConnectionChanged("alpha"));
        assertEquals(0, count());
    }

    @Test
    void rejectsUnauthorizedChangesAndMixedIncompatibleGroupsWithoutPartialGrant() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("arm", ARM, "rtd1619b");
        SpkArtifactDto item = packages.upload(file("3.0-1", "x86_64"), "admin");
        ObjectNode request = assign("alpha", "TEST", item);
        mvc.perform(get(ADMIN).param("packageId", "fixture")).andExpect(status().isUnauthorized());
        mvc.perform(post(ADMIN + "/apply")
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(request.toString())).andExpect(status().isForbidden());
        assertFalse(preview(request).path("canApply").asBoolean());
        packages.state(item.getId(), "APPROVED", "admin");
        request.putArray("deviceIds").add("alpha").add("arm");
        JsonNode blocked = preview(request);
        assertFalse(blocked.path("canApply").asBoolean());
        assertFalse(blocked.path("devices").get(1).path("problem").asText().isBlank());
        mvc.perform(command("apply",
                request.put("fingerprint", blocked.path("fingerprint").asText()))).andExpect(status().isConflict());
        assertEquals(0, count());
        ObjectNode good = assign("alpha", "TEST", item);
        good.put("fingerprint", preview(good).path("fingerprint").asText());
        mvc.perform(command("apply", good)).andExpect(status().isOk());
        mvc.perform(command("apply", good)).andExpect(status().isConflict());
    }

    @Test
    void policyAndDigestAreRecheckedOnReadAndBeforeRollback() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto old = approved("4.0-1");
        SpkArtifactDto next = approved("4.0-2");
        String address = first(assign("alpha", "TEST", old));
        apply(assign("alpha", "TEST", next));
        policy.save(new SpkSourcePolicy(policy.current().version(),
                false,
                true,
                List.of()),
            "admin");
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        assertFalse(preview(action("alpha", "ROLLBACK")).path("canApply").asBoolean());
        policy.save(new SpkSourcePolicy(policy.current().version(),
                true,
                false,
                List.of()),
            "admin");
        jdbc.update("UPDATE spk_release_subscriptions SET previous_sha256='mismatch'");
        assertFalse(preview(action("alpha", "ROLLBACK")).path("canApply").asBoolean());
        jdbc.update("UPDATE spk_release_subscriptions SET sha256='mismatch'");
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        apply(action("alpha", "REVOKE"));
        assertEquals(1, artifacts.claimDeletion(old.getId()));
    }

    @Test
    void unlistingAndAgentDisconnectInvalidatePriorGrantsPermanently() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto old = approved("5.0-1");
        SpkArtifactDto next = approved("5.0-2");
        packages.state(old.getId(), "PUBLISHED", "admin");
        packages.state(next.getId(), "PUBLISHED", "admin");
        String address = first(assign("alpha", "STABLE", old));
        apply(assign("alpha", "STABLE", next));
        assertEquals(2,
            retention
                .published("fixture", 0, System.currentTimeMillis())
                .stream()
                .filter(row -> row.referenced())
                .count());
        packages.state(old.getId(), "UNLISTED", "admin");
        assertFalse(preview(action("alpha", "ROLLBACK")).path("canApply").asBoolean());
        mvc.perform(get(spk(address, next))).andExpect(status().isOk());
        packages.state(next.getId(), "WITHDRAWN", "admin");
        assertEquals(0, count());
        packages.state(next.getId(), "APPROVED", "admin");
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        first(assign("alpha", "TEST", next));
        jdbc.update("UPDATE spk_devices SET last_sync_at=NULL,snapshot_json=NULL WHERE id='alpha'");
        events.publishEvent(new DeviceAgentRevoked("alpha"));
        assertEquals(0, count());
    }

    @Test
    void offlineCanStillPauseAndRevokeButCannotIssueOrResume() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = approved("6.0-1");
        String address = first(assign("alpha", "DEVELOPMENT", item));
        jdbc.update("UPDATE spk_devices SET error='offline' WHERE id='alpha'");
        session.clearCache();
        mvc.perform(get(spk(address, item))).andExpect(status().isNotFound());
        assertFalse(preview(action("alpha", "ROTATE")).path("canApply").asBoolean());
        apply(action("alpha", "PAUSE"));
        assertFalse(preview(action("alpha", "RESUME")).path("canApply").asBoolean());
        assertEquals(0, artifacts.claimDeletion(item.getId()));
        apply(action("alpha", "REVOKE"));
        assertEquals(0, count());
        assertEquals(1, artifacts.claimDeletion(item.getId()));
    }

    @Test
    void rechecksRealFileForEveryCatalogIconAndDownload() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = approved("7.0-1");
        String address = first(assign("alpha", "DEVELOPMENT", item));
        Path file = packages.verificationFile(item.getId());
        byte[] bytes = Files.readAllBytes(file);
        bytes[0] ^= 1;
        Files.write(file, bytes);
        mvc.perform(get(spk(address, item)).header("Range", "bytes=0-1"))
            .andExpect(status().isNotFound())
            .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(catalog(address)).andExpect(status().isNotFound());
        mvc.perform(get(address + "downloads/" + item.getId() + "/icon.png")).andExpect(status().isNotFound());
        assertFalse(preview(assign("alpha", "TEST", item))
                .path("canApply")
                .asBoolean());
    }

    @Test
    void pausingThenDisablingADevicePreventsOldTokenFromReturning() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = approved("8.0-1");
        String address = first(assign("alpha", "TEST", item));
        apply(action("alpha", "PAUSE"));
        String rotated = first(action("alpha", "ROTATE"));
        mvc.perform(get(spk(address, item))).andExpect(status().isNotFound());
        mvc.perform(get(spk(rotated, item))).andExpect(status().isNotFound());
        jdbc.update("UPDATE spk_devices SET enabled=0 WHERE id='alpha'");
        events.publishEvent(new DeviceConnectionChanged("alpha"));
        assertEquals(0, count());
        jdbc.update("UPDATE spk_devices SET enabled=1 WHERE id='alpha'");
        mvc.perform(get(spk(rotated, item))).andExpect(status().isNotFound());
    }

    @Test
    void aDeviceMovedToProductionNeedsANewPreview() throws Exception {
        device("alpha", INTEL, "geminilake");
        ObjectNode input = assign("alpha", "TEST", approved("9.0-1"));
        input.put("fingerprint", preview(input).path("fingerprint").asText());
        jdbc.update("UPDATE spk_devices SET environment='PRODUCTION' WHERE id='alpha'");
        session.clearCache();
        mvc.perform(command("apply", input)).andExpect(status().isConflict());
        assertEquals(0, count());
    }

    @Test
    void requiredDependenciesBlockPublicAndDeviceReleaseAndAreRecheckedOnApply() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto app = packages.upload(file("3.0",
                "x86_64",
                "fixture",
                "install_dep_packages=\"runtime>=2.0\""),
            "admin");
        packages.state(app.getId(), "APPROVED", "admin");
        ObjectNode request = assign("alpha", "TEST", app);
        JsonNode blocked = preview(request);
        assertFalse(blocked.path("canApply").asBoolean());
        assertTrue(blocked
                .path("devices")
                .get(0)
                .path("problem")
                .asText()
                .contains("runtime"));
        assertThrows(ArtifactException.class, () ->
            packages.state(app.getId(), "PUBLISHED", "admin"));
        SpkArtifactDto runtime = packages.upload(file("2.0",
                "x86_64",
                "runtime",
                "sspks_recommend_packages=\"optional\""),
            "admin");
        packages.state(runtime.getId(), "APPROVED", "admin");
        packages.state(runtime.getId(), "PUBLISHED", "admin");
        JsonNode ready = preview(request);
        assertTrue(ready.path("canApply").asBoolean(), ready::toString);
        packages.state(app.getId(), "PUBLISHED", "admin");
        assertEquals("PUBLISHED", packages.find(app.getId(), false).getState());
        packages.state(runtime.getId(), "UNLISTED", "admin");
        request.put("fingerprint", ready.path("fingerprint").asText());
        mvc.perform(command("apply", request)).andExpect(status().isConflict());
        assertEquals(0, count());
    }

    private void sync(String id,
        String version,
        String status) throws Exception {
        DevicePackageDto pkg = new DevicePackageDto("fixture",
            "Demo",
            version,
            status,
            List.of());
        DeviceSnapshotDto snapshot = new DeviceSnapshotDto(INTEL,
            "geminilake",
            "7.2-69057",
            100L,
            List.of(),
            List.of(pkg));
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE spk_devices SET snapshot_json=?,last_sync_at=?,last_attempt_at=? WHERE id=?",
            json.writeValueAsString(snapshot),
            now,
            now,
            id);
        session.clearCache();
    }

    @Test
    void aSmallerBatchStillProtectsTheRemainingMembersAndShowsMissingFeedback() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", INTEL, "geminilake");
        device("gamma", INTEL, "geminilake");
        SpkArtifactDto next = approved("9.0-4");
        ObjectNode batch = assign("alpha", "TEST", next)
            .put("policy", "PAUSE")
            .put("failureThreshold", 3);
        batch.putArray("deviceIds").add("alpha").add("beta").add("gamma");
        apply(batch);
        apply(action("gamma", "REVOKE"));
        jdbc.update("UPDATE spk_release_guards SET started_at=started_at-1000");
        sync("alpha", "9.0-4", "STOPPED");
        sync("beta", "9.0-3", "STOPPED");
        channels.guardReleases();
        assertFalse(channels.list("fixture").getFirst().paused());
        mvc.perform(get(ADMIN)
                .param("packageId", "fixture")
                .with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].failureThreshold").value(3))
            .andExpect(jsonPath("$.data[0].guard.threshold").value(2))
            .andExpect(jsonPath("$.data[0].guard.members").value(2))
            .andExpect(jsonPath("$.data[0].guard.failed").value(1))
            .andExpect(jsonPath("$.data[0].guard.unknown").value(1))
            .andExpect(jsonPath("$.data[1].guard.feedback").value("OTHER_VERSION"));
        sync("beta", "9.0-4", "RUNNING");
        assertEquals("RUNNING",
            channels.list("fixture").getLast().guard().feedback());
        sync("beta", "9.0-4", "STOPPED");
        jdbc.update("UPDATE spk_devices SET last_sync_at=last_sync_at-310000 WHERE id='beta'");
        session.clearCache();
        channels.guardReleases();
        assertEquals("STALE",
            channels.list("fixture").getLast().guard().feedback());
        sync("beta", "9.0-4", "STOPPED");
        channels.guardReleases();
        assertTrue(channels
                .list("fixture")
                .stream()
                .allMatch(row -> row.paused()));
    }

    @Test
    void freshScopedAnomaliesRollBackGroupAndPauseTargetsWithoutHistory() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", INTEL, "geminilake");
        device("other", INTEL, "geminilake");
        SpkArtifactDto old = approved("10.0-1");
        SpkArtifactDto next = approved("10.0-2");
        String address = first(assign("alpha", "TEST", old));
        String other = first(assign("other", "TEST", next));
        ObjectNode batch = assign("alpha", "TEST", next)
            .put("policy", "ROLLBACK")
            .put("failureThreshold", 2);
        mvc.perform(command("preview", batch)).andExpect(status().isBadRequest());
        batch.putArray("deviceIds").add("alpha").add("beta");
        JsonNode result = apply(batch);
        String beta = path(result.path("devices").get(1));
        assertEquals(2,
            result
                .path("devices")
                .get(0)
                .path("after")
                .path("failureThreshold")
                .asInt());
        jdbc.update("UPDATE spk_release_guards SET started_at=started_at-50");
        sync("alpha", "10.0-2", "STOPPED");
        sync("beta", "10.0-1", "STOPPED");
        sync("other", "10.0-2", "STOPPED");
        channels.guardReleases();
        mvc.perform(get(spk(address, next))).andExpect(status().isOk());
        sync("beta", "10.0-2", "STOPPED");
        channels.guardReleases();
        channels.guardReleases();
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(address, old))).andExpect(status().isOk());
        mvc.perform(get(spk(beta, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(other, next))).andExpect(status().isOk());
        assertEquals(List.of("CHANNEL_AUTO_ROLLED_BACK",
                "CHANNEL_AUTO_ROLLBACK_BLOCKED"),
            jdbc.queryForList("SELECT outcome FROM spk_platform_events WHERE outcome LIKE 'CHANNEL_AUTO_%' ORDER BY rowid",
                String.class));
        assertEquals(0,
            jdbc.queryForObject("SELECT COUNT(*) FROM spk_release_guards WHERE batch_id IS NOT NULL",
                Integer.class));
    }

    @Test
    void pausedByFailedAcceptanceAndStalePreviewCannotReopen() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto next = approved("11.0-2");
        String address = first(assign("alpha", "TEST", next).put("policy", "PAUSE"));
        ObjectNode original = action("alpha", "RESUME");
        original.put("fingerprint",
            preview(original).path("fingerprint").asText());
        long now = System.currentTimeMillis();
        jdbc.update("""
            INSERT INTO spk_acceptance_tasks(id,project_id,run_id,node_id,artifact_id,package_id,version,sha256,device_id,device_name,host,
                state,message,created_at,completed_at,deadline,revision,policy_json,checks_json,device_key,identity_hash,target_count,cancel_requested)
            VALUES('a','p','r','n',?,'fixture','11.0-2',?,'alpha','alpha','nas.local','FAILED','failed',?,?,?,1,'{}','[]','key','id',1,0)
            """,
            next.getId(),
            next.getSha256(),
            now,
            now,
            now);
        session.clearCache();
        channels.guardReleases();
        mvc.perform(catalog(address)).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(command("apply", original)).andExpect(status().isConflict());
        assertEquals("PAUSED",
            channels.list("fixture").getFirst().lastAction());
        assertFalse(preview(action("alpha", "RESUME")).path("canApply").asBoolean());
        channels.guardReleases();
        assertTrue(channels.list("fixture").getFirst().paused());
    }

    @Test
    void corruptedRollbackDigestFailsClosedAndOldSnapshotsDoNotTrigger() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto old = approved("12.0-1");
        SpkArtifactDto next = approved("12.0-2");
        String address = first(assign("alpha", "TEST", old));
        sync("alpha", "12.0-2", "STOPPED");
        apply(assign("alpha", "TEST", next).put("policy", "ROLLBACK"));
        channels.guardReleases();
        mvc.perform(get(spk(address, next))).andExpect(status().isOk());
        jdbc.update("UPDATE spk_release_subscriptions SET previous_sha256='invalid'");
        jdbc.update("UPDATE spk_release_guards SET started_at=started_at-1000");
        session.clearCache();
        channels.guardReleases();
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        assertEquals("ROLLBACK_BLOCKED",
            channels.list("fixture").getFirst().lastAction());
    }

    private X509Certificate fixtureCertificate(String alias) throws Exception {
        Path path = storage.resolve(alias + ".p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"),
                "bin",
                "keytool").toString(),
            "-genkeypair",
            "-alias",
            alias,
            "-dname",
            "CN=" + alias,
            "-keyalg",
            "EC",
            "-ext",
            "EKU=clientAuth",
            "-keystore",
            path.toString(),
            "-storepass",
            "test-only",
            "-storetype",
            "PKCS12").start();
        assertEquals(0, keytool.waitFor());
        return (X509Certificate) KeyStore.getInstance(path.toFile(),
            "test-only".toCharArray()).getCertificate(alias);
    }

    private String fingerprint(X509Certificate certificate) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
    }

    @Test
    void certificateBindingCoversDirectoryRangeAndIconsAndAuthenticatesTheProxyItself() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", INTEL, "geminilake");
        SpkArtifactDto next = approved("13.0-2");
        X509Certificate client = fixtureCertificate("client");
        X509Certificate proxy = fixtureCertificate("proxy");
        String hash = fingerprint(client);
        String address = first(assign("alpha", "TEST", next).put("certificateSha256", hash));
        mvc.perform(command("preview",
                assign("beta", "TEST", next).put("certificateSha256", hash))).andExpect(status().isBadRequest());
        String attr = "jakarta.servlet.request.X509Certificate";
        String header = "X-SSPKS-Client-Cert";
        String pem = URLEncoder.encode("-----BEGIN CERTIFICATE-----\n" +
                Base64.getEncoder().encodeToString(client.getEncoded()) +
                "\n-----END CERTIFICATE-----\n",
            StandardCharsets.UTF_8);
        X509Certificate[] direct = { client };
        X509Certificate[] gateway = { proxy };
        mvc.perform(catalog(address)).andExpect(status().isNotFound());
        mvc.perform(get(spk(address, next)).secure(true).header(header, pem)).andExpect(status().isNotFound());
        mvc.perform(get(address + "downloads/" + next.getId() + "/icon.png")).andExpect(status().isNotFound());
        mvc.perform(get(spk(address, next)).requestAttr(attr, direct)).andExpect(status().isNotFound());
        mvc.perform(get(spk(address, next)).secure(true).requestAttr(attr, gateway)).andExpect(status().isNotFound());
        mvc.perform(catalog(address).secure(true).requestAttr(attr, direct)).andExpect(status().isOk());
        mvc.perform(get(spk(address, next))
                .secure(true)
                .requestAttr(attr, direct)
                .header("Range", "bytes=0-1")).andExpect(status().isPartialContent());
        mvc.perform(get(address + "downloads/" + next.getId() + "/icon.png")
                .secure(true)
                .requestAttr(attr, direct)).andExpect(status().isOk());
        mvc.perform(catalog(address)
                .secure(true)
                .requestAttr(attr, gateway)
                .header(header, pem)).andExpect(status().isNotFound());
        ReflectionTestUtils.setField(identity,
            "proxyFingerprint",
            fingerprint(proxy));
        try {
            mvc.perform(catalog(address)
                    .secure(true)
                    .requestAttr(attr, gateway)
                    .header(header, pem, pem)).andExpect(status().isNotFound());
            mvc.perform(catalog(address)
                    .secure(true)
                    .requestAttr(attr, gateway)
                    .header(header, pem)).andExpect(status().isOk());
            mvc.perform(catalog(address)
                    .secure(true)
                    .requestAttr(attr, gateway)
                    .header(header, "broken")).andExpect(status().isNotFound());
        } finally {
            ReflectionTestUtils.setField(identity, "proxyFingerprint", "");
        }
        String newAddress = first(action("alpha", "UNBIND"));
        mvc.perform(get(spk(address, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(newAddress, next))).andExpect(status().isOk());
        String bound = first(action("alpha", "BIND").put("certificateSha256", hash));
        mvc.perform(get(spk(newAddress, next))).andExpect(status().isNotFound());
        mvc.perform(get(spk(bound, next))).andExpect(status().isNotFound());
        apply(action("alpha", "REVOKE"));
        assertEquals(0,
            jdbc.queryForObject("SELECT COUNT(*) FROM spk_release_guards",
                Integer.class));
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM spk_release_subscriptions",
            Integer.class);
    }

    private SpkArtifactDto approved(String version) throws Exception {
        SpkArtifactDto item = packages.upload(file(version, "x86_64"), "admin");
        packages.state(item.getId(), "APPROVED", "admin");
        return item;
    }

    private MockHttpServletRequestBuilder catalog(String path) {
        return post(path)
            .param("unique", INTEL)
            .param("arch", "geminilake")
            .param("major", "7")
            .param("minor", "2")
            .param("build", "69057");
    }

    private String spk(String address, SpkArtifactDto item) {
        return address + "downloads/" + item.getId() + ".spk";
    }

    private ObjectNode action(String device, String operation) {
        ObjectNode body = json
            .createObjectNode()
            .put("packageId", "fixture")
            .put("action", operation);
        if (device != null) body.putArray("deviceIds").add(device);
        return body;
    }

    private ObjectNode assign(String device,
        String channel,
        SpkArtifactDto item) {
        return action(device, "ASSIGN")
            .put("channel", channel)
            .put("artifactId", item.getId());
    }

    private MockHttpServletRequestBuilder command(String suffix,
        ObjectNode body) {
        return post(ADMIN + "/" + suffix)
            .with(user("admin").roles("ADMIN"))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body.toString());
    }

    private JsonNode preview(ObjectNode input) throws Exception {
        return json
            .readTree(mvc
                    .perform(command("preview", input))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private JsonNode apply(ObjectNode input) throws Exception {
        JsonNode plan = preview(input);
        assertTrue(plan.path("canApply").asBoolean());
        ObjectNode confirmed = input
            .deepCopy()
            .put("fingerprint", plan.path("fingerprint").asText());
        return json
            .readTree(mvc
                    .perform(command("apply", confirmed))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private String path(JsonNode device) {
        return URI.create(device.path("url").asText()).getPath();
    }

    private String first(ObjectNode input) throws Exception {
        return path(apply(input).path("devices").get(0));
    }

    private void device(String id, String model, String arch) throws Exception {
        DeviceSnapshotDto snapshot = new DeviceSnapshotDto(model,
            arch,
            "7.2-69057",
            100L,
            List.of(),
            List.of());
        long sampled = System.currentTimeMillis() - 1000;
        jdbc.update("""
            INSERT INTO spk_devices(id,name,environment,group_name,host,fallback_host,port,username,auth_type,
                timeout_seconds,enabled,sync_minutes,last_sync_at,last_attempt_at,snapshot_json,revision)
            VALUES(?,?,'TEST','','nas.local','',22,'operator','PASSWORD',10,1,30,?,?,?,1)
            """,
            id,
            id,
            sampled,
            sampled,
            json.writeValueAsString(snapshot));
    }

    private MockMultipartFile file(String version,
        String arch) throws IOException {
        return file(version, arch, "fixture", "");
    }

    private MockMultipartFile file(String version,
        String arch,
        String packageId,
        String dependencies) throws IOException {
        String info = """
        package="%s"
        version="%s"
        arch="%s"
        os_min_ver="7.0-40000"
        %s
        """.formatted(packageId, version, arch, dependencies);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
            entry(tar, "PACKAGE_ICON.PNG", ICON);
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

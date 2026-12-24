package com.morningtider.spk.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.repository.mapper.RepositoryRetentionMapper;
import com.morningtider.spk.repository.service.DsmAcceptanceSourceService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 多设备并行验收时的目录、下载权限和制品保留。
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
class DsmDeviceAcceptanceTest {

    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private ObjectMapper json;

    @Resource
    private SpkSourceService policy;

    @Resource
    private SpkArtifactMapper artifacts;

    @Resource
    private RepositoryRetentionMapper retention;

    @Resource
    private DsmAcceptanceSourceService sources;

    private static final String ADMIN =
        "/api/admin/repository/devices/{id}/packages/fixture/acceptance";
    private static final String INTEL = "synology_geminilake_920+";
    private static final String ARM = "synology_rtd1619b_223";

    @Resource
    private PackageStore packages;

    @Resource
    private MockMvc mvc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void targetsStaySeparateAndAreIndependentlyRevocable() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("beta", ARM, "rtd1619b");
        SpkArtifactDto alpha = packages.upload(file("1.0-1", "x86_64"),
            "admin");
        SpkArtifactDto beta = packages.upload(file("1.0-2", "armv8"), "admin");
        assertThrows(ArtifactException.class, () ->
            sources.selectDevice("alpha", "fixture", beta.getId(), true));
        String first = issue("alpha", alpha);
        String second = issue("beta", beta);
        mvc.perform(get("/api/admin/repository/packages/fixture/acceptance").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].deviceId").value("alpha"))
            .andExpect(jsonPath("$.data[0].url").doesNotExist())
            .andExpect(jsonPath("$.data[1].architecture").value("rtd1619b"));
        mvc.perform(get(ADMIN, "beta").with(user("admin").roles("ADMIN")))
            .andExpect(jsonPath("$.data.artifactId").value(beta.getId()))
            .andExpect(jsonPath("$.data.url").doesNotExist());
        String download = second + "downloads/" + beta.getId();
        mvc.perform(post(second)
                .param("unique", ARM)
                .param("arch", "rtd1619b")
                .param("major", "7")
                .param("minor", "2")
                .param("build", "69057"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.packages[0].link").value("https://repo.example" + download + ".spk"));
        mvc.perform(get(second)
                .param("unique", ARM)
                .param("arch", "rtd1619b")
                .param("major", "7")
                .param("minor", "2")
                .param("build", "69058")).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(second)
                .param("unique", "synology_rtd1619b_423")
                .param("arch", "rtd1619b")
                .param("major", "7")
                .param("minor", "2")
                .param("build", "69057")).andExpect(jsonPath("$.packages").isEmpty());
        mvc.perform(get(download + ".spk").header("Range", "bytes=0-1")).andExpect(status().isPartialContent());
        mvc.perform(get(download + "/icon.png")).andExpect(content().bytes(ICON));
        mvc.perform(get(download + "/icon.png").param("unique", INTEL)).andExpect(status().isNotFound());
        mvc.perform(get(download + ".spk").param("arch", "rtd1619b", "geminilake")).andExpect(status().isNotFound());
        mvc.perform(get(first + "downloads/" + beta.getId() + ".spk")).andExpect(status().isNotFound());
        mvc.perform(delete(ADMIN, "alpha")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isOk());
        mvc.perform(get(first)).andExpect(status().isNotFound());
        mvc.perform(get(download + ".spk")).andExpect(status().isOk());
        jdbc.update("UPDATE spk_devices SET snapshot_json=json_set(snapshot_json, '$.dsmVersion', '7.3-71234') WHERE id='beta'");
        mvc.perform(get(download + ".spk")).andExpect(status().isNotFound());
        assertThrows(ArtifactException.class, () ->
            sources.selectDevice("beta", "fixture", beta.getId(), false));
    }

    @Test
    void switchingReusesTokenAndExpiryWhileRotationOrExpiryRevokesIt() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto old = packages.upload(file("2.0-1", "x86_64"), "admin");
        SpkArtifactDto item = packages.upload(file("2.0-2", "x86_64"), "admin");
        String first = issue("alpha", old);
        Instant deadline = sources
            .deviceSources("fixture", "alpha")
            .getFirst()
            .expiresAt();
        mvc.perform(put(ADMIN, "alpha")
                .param("artifactId", item.getId())
                .with(user("admin").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.version").value("2.0-2"))
            .andExpect(jsonPath("$.data.url").doesNotExist());
        assertEquals(deadline,
            sources.deviceSources("fixture", "alpha").getFirst().expiresAt());
        mvc.perform(get(first + "downloads/" + old.getId() + ".spk")).andExpect(status().isNotFound());
        mvc.perform(get(first + "downloads/" + item.getId() + ".spk")).andExpect(status().isOk());
        String second = issue("alpha", item);
        mvc.perform(get(first)).andExpect(status().isNotFound());
        jdbc.update("UPDATE spk_device_acceptance_sources SET expires_at=0");
        mvc.perform(get(second)).andExpect(status().isNotFound());
        assertTrue(sources.deviceSources("fixture", null).isEmpty());
        assertEquals(1, artifacts.claimDeletion(item.getId()));
    }

    @Test
    void activeSourceProtectsBothDraftAndPublishedArtifactUntilUnlisted() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = packages.upload(file("3.0-1", "x86_64"), "admin");
        String path = issue("alpha", item);
        assertEquals(0, artifacts.claimDeletion(item.getId()));
        assertTrue(artifacts.retentionCandidates("2100-01-01T00:00:00Z").isEmpty());
        packages.state(item.getId(), "APPROVED", "admin");
        packages.state(item.getId(), "PUBLISHED", "admin");
        assertTrue(retention
                .published("fixture", 0, System.currentTimeMillis())
                .getFirst()
                .referenced());
        packages.state(item.getId(), "UNLISTED", "admin");
        assertEquals(0,
            jdbc.queryForObject("SELECT COUNT(*) FROM spk_device_acceptance_sources",
                Integer.class));
        mvc.perform(get(path + "downloads/" + item.getId() + ".spk")).andExpect(status().isNotFound());
    }

    @Test
    void tighteningSourcePolicyAlsoBlocksPreviouslyIssuedDownloads() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = packages.upload(file("4.0-1", "x86_64"), "admin");
        String path = issue("alpha", item);
        policy.save(new SpkSourcePolicy(policy.current().version(),
                false,
                true,
                List.of()),
            "admin");
        mvc.perform(get(path + "downloads/" + item.getId() + ".spk")).andExpect(status().isNotFound());
        assertThrows(ArtifactException.class, () ->
            sources.selectDevice("alpha", "fixture", item.getId(), true));
    }

    @Test
    void anotherDeviceOfSameModelMustUseItsOwnTokenAfterConnectionReset() throws Exception {
        device("alpha", INTEL, "geminilake");
        device("other", INTEL, "geminilake");
        SpkArtifactDto old = packages.upload(file("5.0-1", "x86_64"), "admin");
        SpkArtifactDto next = packages.upload(file("5.0-2", "x86_64"), "admin");
        String first = issue("alpha", old);
        String second = issue("other", next);
        mvc.perform(get(second + "downloads/" + old.getId() + ".spk")).andExpect(status().isNotFound());
        jdbc.update("UPDATE spk_devices SET last_attempt_at=NULL WHERE id='alpha'");
        events.publishEvent(new DeviceConnectionChanged("alpha"));
        assertThrows(ArtifactException.class, () ->
            sources.selectDevice("alpha", "fixture", next.getId(), true));
        jdbc.update("UPDATE spk_devices SET last_attempt_at=200 WHERE id='alpha'");
        mvc.perform(get(first + "downloads/" + old.getId() + ".spk")).andExpect(status().isNotFound());
        mvc.perform(get(second + "downloads/" + next.getId() + ".spk")).andExpect(status().isOk());
    }

    @Test
    void staleSnapshotCannotIssueOrChangeSource() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = packages.upload(file("5.1-1", "x86_64"), "admin");
        String original = issue("alpha", item);
        jdbc.update("UPDATE spk_devices SET last_sync_at=1 WHERE id='alpha'");
        for (boolean create : List.of(true, false)) {
            assertThrows(ArtifactException.class, () ->
                sources.selectDevice("alpha", "fixture", item.getId(), create));
        }
        mvc.perform(get(original + "downloads/" + item.getId() + ".spk")).andExpect(status().isOk());
    }

    @Test
    void pairingSameModelAfterRevocationCannotReviveOldSource() throws Exception {
        device("alpha", INTEL, "geminilake");
        SpkArtifactDto item = packages.upload(file("5.2-1", "x86_64"), "admin");
        pairAndSync("alpha");
        String original = issue("alpha", item);
        agents.revoke("alpha");
        assertEquals(0,
            jdbc.queryForObject("SELECT COUNT(*) FROM spk_device_acceptance_sources",
                Integer.class));
        pairAndSync("alpha");
        mvc.perform(get(original + "downloads/" + item.getId() + ".spk")).andExpect(status().isNotFound());
        String current = issue("alpha", item);
        mvc.perform(get(current + "downloads/" + item.getId() + ".spk")).andExpect(status().isOk());
    }

    private void pairAndSync(String id) {
        String digest = AgentCredential.digest(AgentCredential.issue());
        agents.pair(id,
            AgentCredential.digest(agents.issue(id).code()),
            digest);
        agents.report(id,
            digest,
            List.of("heartbeat", "inventory-v1"),
            System.currentTimeMillis(),
            "DSM|" + INTEL + "|7.2-69057\nSPACE|65536\nPORTS|1\nEND\n");
        agents.sync(id);
    }

    private String issue(String device,
        SpkArtifactDto artifact) throws Exception {
        byte[] body = mvc
            .perform(put(ADMIN, device)
                    .param("artifactId", artifact.getId())
                    .param("create", "true")
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deviceId").value(device))
            .andExpect(jsonPath("$.data.dsmVersion").value("7.2-69057"))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        JsonNode data = json.readTree(body).path("data");
        return URI.create(data.path("url").asText()).getPath();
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
        String info = """
        package="fixture"
        version="%s"
        arch="%s"
        os_min_ver="7.0-40000"
        """.formatted(version, arch);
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

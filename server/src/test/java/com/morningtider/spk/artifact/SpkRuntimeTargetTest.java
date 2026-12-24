package com.morningtider.spk.artifact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.upstream.component.UpstreamWorkflowApproval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 使用内存数据库和临时 SPK 验证人工实机登记。直接写入测试快照，不访问真实设备。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=runtime-check-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class SpkRuntimeTargetTest {

    private static final String MODEL = "synology_armv8_example";
    private static final String FIRMWARE = "7.2-64570";

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("platform.storage", () ->
            storage.resolve("spks").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate db;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckMapper checks;

    @Resource
    private UpstreamWorkflowApproval approval;

    private final String id = UUID.randomUUID().toString();
    private final String packageId = "fixture-" + id;
    private SpkArtifactDto artifact;
    private String path;
    private long sampledAt;

    @BeforeEach
    void prepare() throws Exception {
        artifact = packages.upload(file());
        path = "/api/admin/packages/" + artifact.getId() + "/runtime-checks";
        sampledAt = System.currentTimeMillis();
        db.update("""
            INSERT INTO spk_devices (id,name,environment,group_name,host,fallback_host,port,username,auth_type,
                timeout_seconds,enabled,sync_minutes,last_attempt_at,last_sync_at,revision)
            VALUES (?,?,'TEST','','test.invalid','',22,'test','PASSWORD',10,1,0,?,?,0)
            """,
            id,
            id,
            sampledAt,
            sampledAt);
        snapshot(MODEL, FIRMWARE, packageId, "1.0", "RUNNING", "AGENT");
    }

    @Test
    void storesServerEvidenceAndKeepsItOutOfLegacyAutomation() throws Exception {
        Approval rule = new Approval(Approval.Mode.AUTO,
            packageId,
            FIRMWARE,
            null,
            null,
            null,
            null,
            null,
            true);
        save(bound("PASSED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deviceId").value(id))
            .andExpect(jsonPath("$.data.sampledAt").value(sampledAt))
            .andExpect(jsonPath("$.data.channel").value("AGENT"))
            .andExpect(jsonPath("$.data.model").value(MODEL))
            .andExpect(jsonPath("$.data.architecture").value("armv8"))
            .andExpect(jsonPath("$.data.installedVersion").value("1.0"))
            .andExpect(jsonPath("$.data.packageStatus").value("RUNNING"));
        assertTrue(checks.latestResults(List.of(artifact.getId()), FIRMWARE).isEmpty());
        assertFalse(approval.verifyRules(rule, artifact).approved());
        assertFalse(packages.publishVerified(artifact.getId(),
                FIRMWARE,
                "tester",
                () -> true));
        save(legacy("PASSED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.deviceId").doesNotExist());
        snapshot(MODEL, FIRMWARE, packageId, "0.9", "STOPPED", null);
        save(bound("FAILED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.installedVersion").value("0.9"))
            .andExpect(jsonPath("$.data.channel").value("SSH"));
        db.update("DELETE FROM spk_devices WHERE id=?", id);
        history()
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].packageStatus").value("STOPPED"))
            .andExpect(jsonPath("$.data[0].installedVersion").value("0.9"))
            .andExpect(jsonPath("$.data[0].channel").value("SSH"))
            .andExpect(jsonPath("$.data[1].model").doesNotExist())
            .andExpect(jsonPath("$.data[2].sampledAt").value(sampledAt))
            .andExpect(jsonPath("$.data[2].deviceId").value(id))
            .andExpect(jsonPath("$.data[2].channel").value("AGENT"));
        assertTrue(approval.verifyRules(rule, artifact).approved());
        assertTrue(packages.publishVerified(artifact.getId(),
                FIRMWARE,
                "tester",
                () -> true));
    }

    @Test
    void rejectsIncompleteBindingAndStaleOrFailedSamplesAtomically() throws Exception {
        save(legacy("FAILED").put("deviceId", id)).andExpect(status().isBadRequest());
        save(legacy("FAILED").put("sampledAt", sampledAt)).andExpect(status().isBadRequest());
        save(bound("PASSED").put("channel", "SSH")).andExpect(status().isBadRequest());
        save(bound("PASSED").put("deviceId", "missing")).andExpect(status().isNotFound());
        save(bound("PASSED").put("sha256", "0".repeat(64))).andExpect(status().isConflict());
        save(bound("PASSED").put("sampledAt", sampledAt - 1)).andExpect(status().isConflict());
        save(bound("INCOMPLETE").put("firmware", "7.3-90123")).andExpect(status().isConflict());
        db.update("UPDATE spk_devices SET enabled=0 WHERE id=?", id);
        save(bound("PASSED")).andExpect(status().isConflict());
        db.update("UPDATE spk_devices SET enabled=1,error='offline' WHERE id=?",
            id);
        save(bound("FAILED")).andExpect(status().isConflict());
        for (long timestamp : List.of(sampledAt - 301000, sampledAt + 60000)) {
            db.update("UPDATE spk_devices SET error=NULL,last_sync_at=?,last_attempt_at=? WHERE id=?",
                timestamp,
                timestamp,
                id);
            save(bound("PASSED").put("sampledAt", timestamp)).andExpect(status().isConflict());
        }
        // 辅表未写入时不能留下任何可触发旧审批的主记录。
        history().andExpect(jsonPath("$.data").isEmpty());
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM spk_runtime_checks WHERE artifact_id=?",
                Integer.class,
                artifact.getId()));
    }

    @Test
    void requiresExactPackageVersionStatusAndDsmCompatibilityForPassedOnly() throws Exception {
        snapshot(MODEL, FIRMWARE, packageId, "1.0", "STOPPED", "SSH");
        save(bound("PASSED")).andExpect(status().isConflict());
        snapshot(MODEL, FIRMWARE, packageId, "2.0", "RUNNING", "SSH");
        save(bound("PASSED")).andExpect(status().isConflict());
        snapshot("synology_armv8_excluded",
            FIRMWARE,
            packageId,
            "1.0",
            "RUNNING",
            "SSH");
        save(bound("PASSED")).andExpect(status().isConflict());
        snapshot("synology_x86_64_example",
            FIRMWARE,
            packageId,
            "1.0",
            "RUNNING",
            "SSH");
        save(bound("PASSED")).andExpect(status().isConflict());
        snapshot(MODEL, "7.0-40000", packageId, "1.0", "RUNNING", "SSH");
        save(bound("PASSED").put("firmware", "7.0-40000")).andExpect(status().isConflict());
        snapshot(MODEL, FIRMWARE, "other", "1.0", "RUNNING", "SSH");
        save(bound("PASSED")).andExpect(status().isConflict());
        save(bound("INCOMPLETE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.installedVersion").doesNotExist())
            .andExpect(jsonPath("$.data.packageStatus").doesNotExist());
        history()
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].model").value(MODEL));
    }

    private ObjectNode legacy(String result) {
        return json
            .createObjectNode()
            .put("sha256", artifact.getSha256())
            .put("result", result)
            .put("firmware", FIRMWARE)
            .put("notes", "人工复核");
    }

    private ObjectNode bound(String result) {
        return legacy(result).put("deviceId", id).put("sampledAt", sampledAt);
    }

    private ResultActions save(ObjectNode request) throws Exception {
        return mvc.perform(post(path)
                .with(user("tester").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)));
    }

    private ResultActions history() throws Exception {
        return mvc.perform(get(path).with(user("tester").roles("ADMIN")));
    }

    private void snapshot(String model,
        String firmware,
        String name,
        String version,
        String status,
        String source) throws Exception {
        DevicePackageDto item = new DevicePackageDto(name,
            name,
            version,
            status,
            List.of());
        DeviceSnapshotDto sample = new DeviceSnapshotDto(model,
            model.equals("synology_x86_64_example") ? "x86_64" : "armv8",
            firmware,
            null,
            List.of(),
            List.of(item),
            source);
        db.update("UPDATE spk_devices SET snapshot_json=? WHERE id=?",
            json.writeValueAsString(sample),
            id);
    }

    private MockMultipartFile file() throws IOException {
        String info = """
        package="%s"
        version="1.0"
        arch="armv8"
        exclude_model="synology_armv8_excluded"
        os_min_ver="7.2-64570"
        """.formatted(packageId);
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

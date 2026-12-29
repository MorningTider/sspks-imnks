package com.morningtider.spk.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.dto.DeviceSupplyDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.device.service.DeviceSupplyService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 使用独立 SQLite、合成 SPK 和设备快照对照预览与实际回退结果，不接入任何真实设备。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-supply-test",
        "platform.repository-base-url=https://supply.example",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class DeviceSupplyTest {

    private static final String PACKAGE_ID = "device-supply";
    private static final String X86 = "synology_r1000_923+";
    private static final String ARM = "synology_rtd1296_220j";

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry props) {
        props.add("platform.upstream.workflow-runner.enabled", () -> false);
        props.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + directory.resolve("supply.sqlite"));
        props.add("platform.storage", () ->
            directory.resolve("artifacts").toString());
        props.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            directory.resolve("dependencies").toString());
        props.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            directory.resolve("images").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private DeviceMapper records;

    @Resource
    private DeviceService devices;

    @Resource
    private DeviceSupplyService supply;

    @Resource
    private PackageStore store;

    @Resource
    private SpkSourceService sources;

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamWorkflowService workflows;

    @Test
    void onlyNewWorkflowDefaultsFollowTheUniqueLiveDeviceProfile() throws Exception {
        String project = projects
            .save(null,
                json.readValue("""
                    {"name":"Fixture","repository":"https://github.com/example/device-profile","source":"RELEASE","releaseAssetSuffix":"arm64.spk"}
                    """,
                    UpstreamProjectDto.class))
            .id();
        DeviceDo arm = records.selectById(device("arm", ARM, "7.2-64570"));
        assertNull(workflows.configuration(project).steps().get(1).targetArchitecture());
        long now = System.currentTimeMillis();
        arm.setLastAttemptAt(now);
        arm.setLastSyncAt(now);
        records.updateById(arm);
        UpstreamWorkflowDto draft = workflows.configuration(project);
        UpstreamWorkflowDto.Step verification = draft.steps().get(1);
        assertEquals("rtd1296", verification.targetArchitecture());
        assertEquals("7.2-64570", verification.value());
        assertEquals(ARM, verification.settings().checks().targetModel());

        DeviceDo x86 = records.selectById(device("x86", X86, "7.4-90080"));
        x86.setLastAttemptAt(now);
        x86.setLastSyncAt(now);
        records.updateById(x86);
        assertNull(workflows.configuration(project).steps().get(1).targetArchitecture());
        workflows.save(project, draft, "admin");
        arm.setEnabled(false);
        records.updateById(arm);
        UpstreamWorkflowDto.Step saved = workflows
            .configuration(project)
            .steps()
            .get(1);
        assertEquals(ARM, saved.settings().checks().targetModel());
        assertEquals("7.2-64570", saved.value());
    }

    @Test
    void comparesPublishedVariantsAndGlobalRollbackAcrossMachines() throws Exception {
        String x86 = device("x86", X86, "7.2-64570");
        String newer = device("newer", X86, "7.4-90080");
        String arm = device("arm", ARM, "7.2-64570");
        String legacy = device("legacy", ARM, "7.0-40000");
        String old = artifact("1.0-1", "x86_64", "", false);
        String shared = artifact("2.0-1", "noarch", "", true);
        String current = artifact("3.0-1", "x86_64", "", true);
        String armOnly = artifact("4.0-1",
            "armv8",
            "os_min_ver=\"7.2-60000\"",
            true);
        String newOnly = artifact("5.0-1",
            "r1000",
            "os_min_ver=\"7.4-90000\"\nmodel=\"" + X86 + "\"",
            true);
        DeviceSupplyDto report = supply.preview(x86, old);
        assertTrue(report.compatible());
        assertTrue(report.canRollback());
        assertEquals(current, report.current().getId());
        assertEquals(old, report.after().getId());
        assertEquals(2, report.affected().size());
        assertTrue(report
                .affected()
                .stream()
                .map(SpkArtifactDto::getId)
                .toList()
                .containsAll(List.of(current, shared)));
        assertEquals(2, report.devices().size());
        assertNull(report
                .devices()
                .stream()
                .filter(impact -> legacy.equals(impact.device().id()))
                .findFirst()
                .orElseThrow()
                .after());
        DeviceSupplyDto retained = supply.preview(newer, old);
        assertTrue(retained.globalRollbackAllowed());
        assertFalse(retained.canRollback());
        assertEquals(newOnly, retained.after().getId());
        DeviceSupplyDto armReport = supply.preview(arm, old);
        assertTrue(armReport.globalRollbackAllowed());
        assertFalse(armReport.compatible());
        assertFalse(armReport.canRollback());
        assertEquals(armOnly, armReport.after().getId());
        assertTrue(armReport.compatibilityReason().contains("架构"));

        assertFalse(store.automaticPublicationPaused(PACKAGE_ID));
        assertEquals("APPROVED", store.find(old, false).getState());
        assertEquals("PUBLISHED", store.find(current, false).getState());
        assertFalse(Files.exists(directory.resolve("artifacts").resolve(old + ".spk.dsm-v1.json")));
        assertEquals(current, offer(X86, "7.2-64570"));
        assertEquals(shared, offer(ARM, "7.0-40000"));
        assertEquals("1.0-1",
            repository.rollback(settings.acceptanceFirmware(),
                PACKAGE_ID,
                old,
                "3.0-1",
                "test"));
        assertTrue(store.automaticPublicationPaused(PACKAGE_ID));
        assertEquals(old, offer(X86, "7.2-64570"));
        assertEquals(newOnly, offer(X86, "7.4-90080"));
        assertEquals(armOnly, offer(ARM, "7.2-64570"));
        assertNull(offer(ARM, "7.0-40000"));
    }

    @Test
    void blocksWrongBaselineNonHistoricalAndUntrustedTargets() throws Exception {
        String arm = device("arm", ARM, "7.2-64570");
        String x86 = device("x86", X86, "7.2-64570");
        String latest = artifact("3.0-1", "noarch", "", true);
        String armOnly = artifact("1.0-1", "armv8", "", false);
        DeviceSupplyDto armPlan = supply.preview(arm, armOnly);
        assertTrue(armPlan.compatible());
        assertFalse(armPlan.globalRollbackAllowed());
        assertTrue(armPlan.rollbackReason().contains("DS920+"));
        assertTrue(armPlan.affected().isEmpty());
        assertFalse(supply.preview(x86, latest).globalRollbackAllowed());
        String beta = artifact("1.0-2", "noarch", "beta=\"yes\"", false);
        assertFalse(supply.preview(x86, beta).globalRollbackAllowed());
        String model = artifact("1.0-3",
            "noarch",
            "exclude_model=\"" + ARM + "\"",
            false);
        assertFalse(supply.preview(arm, model).compatible());
        String expired = artifact("1.0-4",
            "noarch",
            "os_max_ver=\"7.1-50000\"",
            false);
        assertFalse(supply.preview(x86, expired).compatible());
        sources.save(new SpkSourcePolicy(0L, false, true, List.of()),
            "operator");
        DeviceSupplyDto policy = supply.preview(x86, model);
        assertTrue(policy.compatible());
        assertFalse(policy.globalRollbackAllowed());
        assertTrue(policy.rollbackReason().contains("来源策略"));
        assertTrue(policy.devices().isEmpty());
        Files.writeString(directory.resolve("artifacts").resolve(model + ".spk"),
            "corrupt");
        DeviceSupplyDto damaged = supply.preview(x86, model);
        assertFalse(damaged.compatible());
        assertFalse(damaged.canRollback());
        assertTrue(damaged.rollbackReason().contains("摘要"));
    }

    @Test
    void protectsPreviewAndPrefersExactChipOverGenericVariant() throws Exception {
        String arm = device("arm", ARM, "7.2-64570");
        String specific = artifact("3.0-1", "rtd1296", "", true);
        artifact("3.0-1", "armv8", "", true);
        artifact("3.0-1", "noarch", "", true);
        String old = artifact("1.0-1", "noarch", "", false);
        String path = "/api/admin/devices/" + arm + "/supply-preview/" + old;
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        Cookie token = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        MockHttpSession session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("username", "admin")
                    .param("password", "local-supply-test"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        mvc.perform(get(path).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sampledAt").value(12345))
            .andExpect(jsonPath("$.data.current.artifactId").value(specific))
            .andExpect(jsonPath("$.data.after.artifactId").value(specific))
            .andExpect(jsonPath("$.data.selected.artifactId").value(old))
            .andExpect(jsonPath("$.data.affected.length()").value(1))
            .andExpect(jsonPath("$.data.canRollback").value(false))
            .andExpect(jsonPath("$.data.globalRollbackAllowed").value(true))
            .andExpect(jsonPath("$.data.host").doesNotExist());
    }

    @Test
    void deviceScopeRequiresNewConfirmationOnSnapshotOrCrossDeviceChanges() throws Exception {
        String arm = device("arm", ARM, "7.2-64570");
        String old = artifact("1.0-1", "armv8", "", false);
        String shared = artifact("2.0-1", "noarch", "", true);
        String specific = artifact("3.0-1", "rtd1296", "", true);
        String other = artifact("4.0-1", "x86_64", "", true);
        assertFalse(supply.devicePreview(arm, old).canRollback());
        DeviceDo row = records.selectById(arm);
        long now = System.currentTimeMillis();
        row.setLastAttemptAt(now);
        row.setLastSyncAt(now);
        records.updateById(row);
        mvc.perform(get("/api/admin/platform/settings/target").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.profiles[0].model").value(ARM))
            .andExpect(jsonPath("$.data.profiles[0].arch").value("rtd1296"))
            .andExpect(jsonPath("$.data.profiles[0].buildArchitecture").value("armv8"))
            .andExpect(jsonPath("$.data.profiles[0].firmware").value("7.2-64570"));
        mvc.perform(get("/api/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.target").value("DSM"));
        mvc.perform(get("/api/public/packages/compatible").param("unique", ARM))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get("/api/public/packages/compatible").param("unique", X86))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get("/api/public/packages/compatible").param("unique", "unknown")).andExpect(status().isBadRequest());
        DeviceSupplyDto report = supply.devicePreview(arm, old);
        assertTrue(report.canRollback());
        assertEquals(old, report.after().getId());
        assertEquals(List.of(specific, shared).stream().sorted().toList(),
            report
                .affected()
                .stream()
                .map(SpkArtifactDto::getId)
                .sorted()
                .toList());
        row.setLastSyncAt(now - 1);
        records.updateById(row);
        assertThrows(DeviceException.class, () ->
            supply.rollback(arm, old, report.confirmation(), "admin"));
        String expected = supply.devicePreview(arm, old).confirmation();
        device("another", ARM, "7.2-64570");
        assertThrows(DeviceException.class, () ->
            supply.rollback(arm, old, expected, "admin"));
        assertEquals(specific, offer(ARM, "7.2-64570"));
        assertFalse(store.automaticPublicationPaused(PACKAGE_ID));
        String path = "/api/admin/devices/" + arm + "/supply-rollback/" + old;
        String proof = supply.devicePreview(arm, old).confirmation();
        mvc.perform(post(path)
                .with(user("user").roles("USER"))
                .with(csrf())
                .param("confirmation", proof)).andExpect(status().isForbidden());
        mvc.perform(post(path)
                .with(user("admin").roles("ADMIN"))
                .param("confirmation", proof)).andExpect(status().isForbidden());
        mvc.perform(post(path)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .param("confirmation", proof)).andExpect(status().isOk());
        assertEquals(old, offer(ARM, "7.2-64570"));
        assertEquals(other, offer(X86, "7.2-64570"));
        assertTrue(store.automaticPublicationPaused(PACKAGE_ID));
        assertThrows(DeviceException.class, () ->
            supply.rollback(arm, old, proof, "admin"));
    }

    private String offer(String model, String firmware) {
        return repository
            .compatiblePublished(firmware, DsmTarget.fromUnique(model))
            .stream()
            .filter(item -> PACKAGE_ID.equals(item.getPackageId()))
            .map(SpkArtifactDto::getId)
            .findFirst()
            .orElse(null);
    }

    private String device(String name,
        String model,
        String firmware) throws Exception {
        String id = devices
            .save(null,
                new DeviceInputDto(name,
                    "TEST",
                    null,
                    name + ".example",
                    null,
                    null,
                    null,
                    null,
                    null,
                    true,
                    0,
                    null))
            .id();
        DeviceDo row = records.selectById(id);
        row.setLastSyncAt(12345L);
        row.setSnapshotJson(json.writeValueAsString(new DeviceSnapshotDto(model,
                    DsmTarget.fromUnique(model).arch(),
                    firmware,
                    null,
                    null,
                    List.of())));
        records.updateById(row);
        return id;
    }

    private String artifact(String version,
        String arch,
        String extra,
        boolean publish) throws Exception {
        String metadata = """
        package="device-supply"
        version="%s"
        arch="%s"
        displayname="Supply"
        %s
        """.formatted(version, arch, extra);
        if (!extra.contains("os_min_ver")) metadata +=
            "os_min_ver=\"7.0-40000\"\n";
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(payload))) {
            entry(tar, "VERSION", version.getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(file)) {
            entry(tar, "INFO", metadata.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
        }
        String id = store
            .upload(new MockMultipartFile("file", file.toByteArray()))
            .getId();
        store.state(id, "APPROVED", "test");
        if (publish) store.state(id, "PUBLISHED", "test");
        return id;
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

package com.morningtider.spk.preflight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto.Item;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.component.LiveDirectoryReader;
import com.morningtider.spk.source.component.PublicFeedParser;
import com.morningtider.spk.source.component.SynologyDownloadCenter;
import com.morningtider.spk.source.component.SynologyDownloadCenter.Match;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 用测试专属数据库和真实 SPK 验证依赖可见性，只替换第三方目录网络读取。
 */
@SpringBootTest(properties = {
        "platform.admin-password=availability-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
    })
@AutoConfigureMockMvc
class DependencyAvailabilityTest {

    private static final String DSM = "7.2-69057";
    private static final DsmTarget NAS = DsmTarget.DEFAULT;
    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private PackageStore packages;

    @Resource
    private TransactionTemplate transaction;

    @Resource
    private DependencyAvailabilityService service;

    @MockitoBean
    private LiveDirectoryReader reader;

    @MockitoBean
    private SynologyDownloadCenter center;

    @BeforeEach
    void noOfficialNetwork() {
        when(center.lookup(any(), any(), anyBoolean())).thenReturn(id ->
            new Match(null, "无匹配目录"));
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("availability.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @AfterEach
    void removeSource() {
        db.update("DELETE FROM spk_external_feeds WHERE source_id='source'");
        db.update("DELETE FROM spk_external_sources WHERE id='source'");
    }

    @Test
    void planBindsOnlyApprovedBuildsWithExactRollbackAndRefusesProduction() throws Exception {
        device("lab",
            1000,
            new DevicePackageDto("Existing",
                "Existing",
                "1.0",
                "RUNNING",
                List.of()));
        SpkArtifactDto previous = artifact("Existing", "1.0", "", null);
        stable("Base", "1.0", "");
        stable("Existing", "2.0", "install_dep_packages=\"Base>=1.0\"");
        SpkArtifactDto app = artifact("Application",
            "1.0",
            "install_dep_packages=\"Existing>=2.0\"",
            null);
        String url =
            "/api/admin/devices/lab/dependency-availability/" +
            app.getId() +
            "/test-plan";
        mvc.perform(post(url).with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(post(url).with(user("reader").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(url).with(user("admin").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
        db.update("UPDATE spk_artifact_origins SET kind='BUILD',run_id='test',build_revision_id='revision' WHERE initial=1 AND artifact_id IN (SELECT id FROM spk_artifacts WHERE package_id IN ('Existing','Base','Application'))");
        mvc.perform(post(url).with(user("admin").roles("ADMIN")).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps.length()").value(3))
            .andExpect(jsonPath("$.data.steps[0].packageId").value("Base"))
            .andExpect(jsonPath("$.data.steps[1].target.version").value("2.0"))
            .andExpect(jsonPath("$.data.steps[1].baseline.sha256").value(previous.getSha256()))
            .andExpect(jsonPath("$.data.steps[2].target.artifactId").value(app.getId()));
        db.update("UPDATE spk_devices SET environment='PRODUCTION' WHERE id='lab'");
        mvc.perform(post(url).with(user("admin").roles("ADMIN")).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void deviceExpandsStableDependenciesButPublicScopeExcludesInstalledVersions() throws Exception {
        device("online",
            1000,
            new DevicePackageDto("Runtime",
                "Runtime",
                "2.1",
                "RUNNING",
                List.of()));
        stable("Foundation", "1.0", "");
        stable("Library", "1.2", "install_dep_packages=\"Foundation>=1.0\"");
        SpkArtifactDto app = artifact("Candidate",
            "1.0",
            """
            install_dep_packages="Runtime>=2.0:Library>=1.0"
            sspks_recommend_packages="Extras"
            """,
            null);
        String url =
            "/api/admin/devices/online/dependency-availability/" + app.getId();
        mvc.perform(post(url).with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(post(url).with(user("reader").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(url).with(user("admin").roles("ADMIN")).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.artifactId").value(app.getId()))
            .andExpect(jsonPath("$.data.sha256").value(app.getSha256()))
            .andExpect(jsonPath("$.data.canPublish").value(true))
            .andExpect(jsonPath("$.data.installationOrder.length()").value(2))
            .andExpect(jsonPath("$.data.installationOrder[0]").value("Foundation 1.0"))
            .andExpect(jsonPath("$.data.installationOrder[1]").value("Library 1.2"))
            .andExpect(jsonPath("$.data.items[0].selectedSource").value("INSTALLED"))
            .andExpect(jsonPath("$.data.items[2].path").value("Candidate → Library → Foundation"))
            .andExpect(jsonPath("$.data.items[3].kind").value("RECOMMENDED"))
            .andExpect(jsonPath("$.data.items[3].verdict").value("WARNING"));
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
        expire("online");
        DependencyAvailabilityDto stale = service.inspectCached("online",
            app.getId());
        assertFalse(stale.canPublish());
        assertTrue(stale.installationOrder().isEmpty());
        assertTrue(stale.items().getFirst().reason().contains("五分钟"));
        verifyNoInteractions(reader);
    }

    @Test
    void channelRequiresCurrentPinAndFreshDeviceWhileShowingStableVersion() throws Exception {
        device("pinned", 1000);
        device("peer", 1000);
        stable("Bridge", "1.0", "");
        pin("pinned", artifact("Bridge", "2.0", "", null));
        SpkArtifactDto app = artifact("PinnedApp",
            "1.0",
            "install_dep_packages=\"Bridge>=2.0\"",
            null);
        DependencyAvailabilityDto result = service.inspectCached("pinned",
            app.getId());
        assertTrue(result.canPublish(), result::toString);
        Item item = result.items().getFirst();
        assertEquals("CHANNEL", item.selectedSource());
        assertEquals("TEST", item.channel());
        assertEquals("1.0", item.stableVersion());
        assertEquals("2.0", item.channelVersion());
        assertFalse(service.inspectCached("peer", app.getId()).canPublish());
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
        db.update("UPDATE spk_release_subscriptions SET paused=1 WHERE device_id='pinned'");
        assertFalse(service.inspectCached("pinned", app.getId()).canPublish());
        db.update("UPDATE spk_release_subscriptions SET paused=0 WHERE device_id='pinned'");
        expire("pinned");
        assertFalse(service.inspectCached("pinned", app.getId()).canPublish());
    }

    @Test
    void publicDependencyUsesVerifiedOfficialDownloadsOnlyForUnclaimedRequiredItems() throws Exception {
        source();
        live("LIVE",
            entry("PublicLib", "2.0", "SupportLib"),
            entry("SupportLib", "1.2", ""));
        SpkArtifactDto app = artifact("MediaFixture",
            "1.0",
            "install_dep_packages=\"OfficialRuntime>=3.1:PublicLib>=2.0\"\nsspks_recommend_packages=\"OptionalTools\"",
            null);
        when(center.lookup(NAS, DSM, true)).thenReturn(id -> {
            assertEquals("OfficialRuntime", id);
            return new Match("3.2-7", null);
        });
        DependencyAvailabilityDto fresh = service.evaluate(app.getId(),
            DSM,
            NAS);
        assertTrue(fresh.canPublish(), fresh::toString);
        assertEquals("SYNOLOGY", fresh.items().getFirst().selectedSource());
        assertEquals("群晖下载中心", fresh.items().getFirst().externalName());
        assertEquals(List.of("OfficialRuntime 3.2-7", "SupportLib 1.2", "PublicLib 2.0"),
            fresh.installationOrder());
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
        when(center.lookup(NAS, DSM, true)).thenReturn(id ->
            new Match("3.0-1", null));
        DependencyAvailabilityDto outdated = service.evaluate(app.getId(),
            DSM,
            NAS);
        assertFalse(outdated.canPublish());
        assertTrue(outdated.items().getFirst().reason().contains("3.0-1"));
        artifact("OfficialRuntime", "4.0", "", null);
        when(center.lookup(NAS, DSM, true)).thenReturn(id -> {
            throw new AssertionError("已保留或已有供源的 ID 不应请求群晖");
        });
        DependencyAvailabilityDto reserved = service.evaluate(app.getId(),
            DSM,
            NAS);
        assertFalse(reserved.canPublish());
        assertTrue(reserved.items().getFirst().reason().contains("受平台保护"));
    }

    @Test
    void externalCacheRequiresLiveFeedAndExactTargetRevisionAndNeverReadsNetworkInTransaction() throws Exception {
        device("external", 1000);
        stable("Shared", "1.2", "");
        SpkArtifactDto app = artifact("ExternalApp",
            "1.0",
            "install_dep_packages=\"Ext>=1.0\"",
            null);
        source();
        DsmExternalPackageVo ext = entry("Ext", "1.0", "Shared>=1.0");
        live("LIVE", ext);
        assertFalse(service.inspectCached("external", app.getId()).canPublish());
        verifyNoInteractions(reader);
        DependencyAvailabilityDto fresh = service.evaluate(app.getId(),
            DSM,
            NAS);
        assertTrue(fresh.canPublish(), fresh::toString);
        assertTrue(fresh.externalChecked());
        assertEquals(List.of("Shared 1.2", "Ext 1.0"),
            fresh.installationOrder());
        assertEquals("EXTERNAL", fresh.items().getFirst().selectedSource());
        assertEquals("Example", fresh.items().getFirst().externalName());
        transaction.executeWithoutResult(status -> {
            assertTrue(service.inspect("external", app.getId()).canPublish());
            assertTrue(service.evaluate(app.getId(), DSM, NAS).canPublish());
            assertTrue(service.inspectCached("external", app.getId()).canPublish());
        });
        assertFalse(service
                .evaluateCached(app.getId(),
                    DSM,
                    new DsmTarget("synology_geminilake_420+", "geminilake"))
                .canPublish());
        assertFalse(service
                .evaluateCached(app.getId(), DSM, new DsmTarget(null, "x86_64"))
                .canPublish());
        assertFalse(service.evaluateCached(app.getId(), "7.3-80000", NAS).canPublish());
        db.update("UPDATE spk_external_feeds SET revision='changed' WHERE source_id='source'");
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
        verify(reader).read(anyList(), eq(NAS), eq("chs"));
        live("FALLBACK", ext);
        assertFalse(service.inspect("external", app.getId()).canPublish());
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
        live("FAILED");
        assertFalse(service.evaluate(app.getId(), DSM, NAS).canPublish());
    }

    @Test
    void detectsCyclesAndRevisesSharedChoiceWhenLaterConstraintIsStricter() throws Exception {
        device("mixed", 1000);
        stable("Common", "1.0", "");
        pin("mixed", artifact("Common", "2.0", "", null));
        SpkArtifactDto app = artifact("Planner",
            "1.0",
            "install_dep_packages=\"Common>=1.0:Adapter\"",
            null);
        source();
        live("LIVE", entry("Adapter", "1.0", "Common<2.0"));
        DependencyAvailabilityDto plan = service.inspect("mixed", app.getId());
        assertTrue(plan.canPublish(), plan::toString);
        assertEquals(List.of("Common 1.0", "Adapter 1.0"),
            plan.installationOrder());
        assertEquals("STABLE", plan.items().getFirst().selectedSource());
        live("LIVE",
            entry("Adapter", "1.0", "Other"),
            entry("Other", "1.1", "Adapter"));
        DependencyAvailabilityDto loop = service.inspect("mixed", app.getId());
        assertFalse(loop.canPublish());
        assertTrue(loop
                .items()
                .stream()
                .anyMatch(item -> item.reason().contains("循环依赖")));
    }

    @Test
    void respectsDsmSectionsAndKeepsOptionalMetadataOutOfRequiredGate() throws Exception {
        SpkArtifactDto app = artifact("Future",
            "1.0",
            """
            install_dep_packages="Ignored"
            sspks_recommend_packages="Extra?"
            """,
            "[FutureRuntime]\ndsm_min_ver=7.4-90080\npkg_min_ver=1.0\n");
        source();
        DependencyAvailabilityDto today = service.evaluate(app.getId(),
            DSM,
            NAS);
        assertTrue(today.canPublish(), today::toString);
        assertTrue(today.items().isEmpty());
        assertTrue(today
                .warnings()
                .stream()
                .anyMatch(text -> text.contains("推荐依赖")));
        assertFalse(service.evaluateCached(app.getId(), "7.4-90080", NAS).canPublish());
        SpkArtifactDto malformed = artifact("BadRules",
            "1.0",
            "install_dep_packages=\"A?1\"",
            null);
        assertFalse(service.evaluate(malformed.getId(), DSM, NAS).canPublish());
        verifyNoInteractions(reader);
    }

    @Test
    void conflictAndUnavailableVersionsBlockWithoutProposingDowngrades() throws Exception {
        device("newer",
            1000,
            new DevicePackageDto("Engine",
                "Engine",
                "3.0",
                "RUNNING",
                List.of()));
        stable("Engine", "1.0", "");
        SpkArtifactDto blocked = artifact("Older",
            "1.0",
            "install_dep_packages=\"Engine<2.0\"",
            null);
        assertTrue(service.evaluateCached(blocked.getId(), DSM, NAS).canPublish());
        assertFalse(service.inspectCached("newer", blocked.getId()).canPublish());
        SpkArtifactDto conflict = artifact("Exclusive",
            "1.0",
            "install_conflict_packages=\"Engine>=3.0\"",
            null);
        assertFalse(service.inspectCached("newer", conflict.getId()).canPublish());
        SpkArtifactDto impossible = artifact("Mixed",
            "1.0",
            """
            install_dep_packages="Engine"
            install_conflict_packages="Engine>=1.0"
            """,
            null);
        assertFalse(service.evaluateCached(impossible.getId(), DSM, NAS).canPublish());
    }

    @Test
    void publicReleaseRechecksLocalVisibilityAndNeverUsesOneDevicesInstalledPackage() throws Exception {
        device("localOnly",
            1000,
            new DevicePackageDto("Unlisted",
                "Unlisted",
                "1.0",
                "RUNNING",
                List.of()));
        SpkArtifactDto candidate = artifact("PublicCandidate",
            "1.0",
            """
            install_dep_packages="Unlisted>=1.0"
            sspks_recommend_packages="Optional"
            """,
            null);
        assertTrue(service.inspectCached("localOnly", candidate.getId()).canPublish());
        SpkFileVerification verified = packages.verifyFile(candidate.getId());
        assertThrows(ArtifactException.class, () ->
            packages.state(candidate.getId(), "PUBLISHED", "admin"));
        assertThrows(ArtifactException.class, () ->
            packages.publish(verified, "admin"));
        assertEquals("APPROVED",
            packages.find(candidate.getId(), false).getState());
        stable("Unlisted", "1.0", "");
        assertTrue(service.evaluateVerified(verified, DSM, NAS).canPublish());
        packages.state(candidate.getId(), "PUBLISHED", "admin");
        assertEquals("PUBLISHED",
            packages.find(candidate.getId(), false).getState());
        verifyNoInteractions(reader);
    }

    @Test
    void staleExternalEvidenceAndPackageReservedSinceRefreshAreIgnored() throws Exception {
        SpkArtifactDto app = artifact("HiddenApp",
            "1.0",
            "install_dep_packages=\"Hidden>=1.0\"",
            null);
        source();
        DsmExternalPackageVo external = entry("Hidden", "1.1", "");
        PublicFeedParser.Directory directory = new PublicFeedParser.Directory(List.of(external),
            1,
            0,
            0);
        when(reader.read(anyList(), eq(NAS), eq("chs"))).thenReturn(Map.of("source",
                new LiveDirectoryReader.Read(directory,
                    "LIVE",
                    "",
                    System.currentTimeMillis() - 360000)));
        assertFalse(service.evaluate(app.getId(), DSM, NAS).canPublish());
        live("LIVE", external);
        assertTrue(service.evaluate(app.getId(), DSM, NAS).canPublish());
        artifact("Hidden", "1.0", "", null);
        assertFalse(service.evaluateCached(app.getId(), DSM, NAS).canPublish());
    }

    @Test
    void verifiedSnapshotReusesDigestButRejectsFileChange() throws Exception {
        SpkArtifactDto app = artifact("Verified", "1.0", "", null);
        SpkFileVerification verified = packages.verifyFile(app.getId());
        source();
        assertTrue(service.evaluateVerified(verified, DSM, NAS).canPublish());
        Files.setLastModifiedTime(verified.file(),
            FileTime.fromMillis(verified.attributes().lastModifiedTime().toMillis() - 5000));
        assertThrows(ArtifactException.class, () ->
            service.evaluateVerified(verified, DSM, NAS));
        verifyNoInteractions(reader);
    }

    private void device(String id,
        long age,
        DevicePackageDto... installed) throws Exception {
        DeviceSnapshotDto snapshot = new DeviceSnapshotDto(NAS.unique(),
            NAS.arch(),
            DSM,
            100L,
            List.of(),
            List.of(installed));
        long sampled = System.currentTimeMillis() - age;
        db.update("""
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

    private void expire(String id) {
        db.update("UPDATE spk_devices SET last_sync_at=? WHERE id=?",
            System.currentTimeMillis() - 350000,
            id);
    }

    private void source() {
        db.update("INSERT INTO spk_external_sources(id,name,url,firmware) VALUES('source','Example','https://feed.example/',?)",
            DSM);
        db.update("INSERT INTO spk_external_feeds(source_id,enabled,priority,allow_ids,deny_ids,fallback,revision) VALUES('source',1,1,'','',0,?)",
            UUID.randomUUID().toString());
    }

    private DsmExternalPackageVo entry(String id,
        String version,
        String depends) {
        return new DsmExternalPackageVo(json
                .createObjectNode()
                .put("package", id)
                .put("version", version)
                .put("deppkgs", depends));
    }

    private void live(String outcome, DsmExternalPackageVo... entries) {
        PublicFeedParser.Directory directory = new PublicFeedParser.Directory(List.of(entries),
            entries.length,
            0,
            0);
        when(reader.read(anyList(), eq(NAS), eq("chs"))).thenReturn(Map.of("source",
                new LiveDirectoryReader.Read(directory,
                    outcome,
                    "",
                    System.currentTimeMillis())));
    }

    private void pin(String deviceId, SpkArtifactDto artifact) {
        db.update("""
            INSERT INTO spk_release_subscriptions(device_id,package_id,token_hash,model,architecture,channel,
                artifact_id,sha256,paused,actor,updated_at,revision)
            VALUES(?,?,?,?,?,'TEST',?,?,0,'admin',0,'1')
            """,
            deviceId,
            artifact.getPackageId(),
            UUID.randomUUID().toString(),
            NAS.unique(),
            NAS.arch(),
            artifact.getId(),
            artifact.getSha256());
    }

    private void stable(String id,
        String version,
        String fields) throws Exception {
        SpkArtifactDto item = artifact(id, version, fields, null);
        packages.state(item.getId(), "PUBLISHED", "admin");
    }

    private SpkArtifactDto artifact(String id,
        String version,
        String extra,
        String ini) throws Exception {
        String info = """
        package="%s"
        version="%s"
        arch="x86_64"
        os_min_ver="7.0-40000"
        %s
        """.formatted(id, version, extra);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
            entry(tar, "PACKAGE_ICON.PNG", ICON);
            if (ini != null) entry(tar,
                "conf/PKG_DEPS",
                ini.getBytes(StandardCharsets.UTF_8));
        }
        SpkArtifactDto item = packages.upload(new MockMultipartFile("file", bytes.toByteArray()),
            "admin");
        packages.state(item.getId(), "APPROVED", "admin");
        return item;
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

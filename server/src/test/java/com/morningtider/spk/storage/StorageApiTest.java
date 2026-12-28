package com.morningtider.spk.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.storage.component.StorageMonitor;
import com.morningtider.spk.storage.dto.StorageReportDto;
import com.morningtider.spk.storage.dto.StorageReportDto.Usage;
import com.morningtider.spk.storage.service.StorageService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** 所有样本都在临时目录和回滚事务中，预览不会执行清理。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-storage-test",
        "SPK_WORKER_PASSWORD=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        "platform.upstream.check-cron=-",
        "platform.upstream.workflow-runner.enabled=false",
        "SPK_BUILD_LOG_RETENTION_DAYS=30",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class StorageApiTest {

    private static final String BASE = "/api/admin/storage";
    private static final String SHA = "a".repeat(64);

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + root.resolve("storage.sqlite"));
        props.add("platform.storage", () ->
            root.resolve("artifacts").toString());
        props.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            root.resolve("dependencies").toString());
        props.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            root.resolve("images").toString());
        props.add("SSPKS_BACKUP_ROOT", () ->
            root.resolve("backups").toString());
    }

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSessionTemplate sql;

    @Resource
    private MockMvc mvc;

    @Resource
    private StorageService service;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private BuildEnvironmentMonitor monitor;

    private MockHttpSession session;
    private Cookie token;

    @BeforeEach
    void login() throws Exception {
        token = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .param("username", "admin")
                    .param("password", "local-storage-test"))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
    }

    @Test
    void readsBoundedFileTypesSharedFilesAndEncodedLogBytes() throws Exception {
        Files.write(Files.createDirectories(root.resolve("images")).resolve(SHA + ".tar"),
            new byte[500]);
        Path deps = Files.createDirectories(root.resolve("dependencies"));
        Files.write(deps.resolve(SHA + ".tar.gz"), new byte[200]);
        Files.createSymbolicLink(deps.resolve("b".repeat(64) + ".tar.gz"),
            deps.resolve(SHA + ".tar.gz"));
        Path backup = Files.createDirectories(root.resolve("backups/sspks-20240101T000000123456Z-0123456789ab"));
        Files.write(backup.resolve("manifest.sha256"), new byte[64]);
        Files.write(backup.resolve("platform.db"), new byte[600]);
        Files.write(backup.resolve("unknown.key"), new byte[900]);
        Files.write(Files.createDirectories(root.resolve("backups/.partial-tmp")).resolve("platform.db"),
            new byte[999]);
        task("alpha");
        task("beta");
        db.update("INSERT INTO spk_build_task_archives VALUES ('alpha','cache',?)",
            SHA);
        db.update("INSERT INTO spk_build_attempt_logs VALUES ('alpha','trace','私有日志')");
        db.update("INSERT INTO spk_build_attempt_phases VALUES ('trace','alpha',-1,'finished',22,'2020-01-01T00:00:00Z')");
        db.update("INSERT INTO spk_build_attempt_logs VALUES ('beta','active','ok')");
        StorageReportDto report = service.report();
        assertEquals(500L, usage(report, "IMAGE").bytes());
        assertEquals(1L, usage(report, "IMAGE").entries());
        assertTrue(report
                .allocations()
                .stream()
                .anyMatch(a -> "多个项目共享".equals(a.project()) && a.bytes() == 500));
        assertEquals(200L, usage(report, "DEPENDENCY").bytes());
        assertFalse(usage(report, "DEPENDENCY").note().isBlank());
        assertEquals(664L, usage(report, "BACKUP").bytes());
        assertTrue(usage(report, "DATABASE").bytes() > 0);
        assertEquals(14L, usage(report, "LOG").bytes());
        assertEquals(12L, report.expiredLogBytes());
        assertEquals(1L, report.expiredLogs());
        assertTrue(report
                .allocations()
                .stream()
                .anyMatch(a ->
                        "LOG".equals(a.kind()) &&
                        "node-alpha".equals(a.worker()) &&
                        "alpha".equals(a.projectId()) &&
                        a.bytes() == 12));
        String body = mvc
            .perform(get(BASE).session(session))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        assertFalse(body.contains(root.toString()));
        assertFalse(body.contains(SHA));
        assertFalse(body.contains("私有日志"));
    }

    @Test
    void previewsOnlyEligibleSpkAndReconcilesSuccessfulRetentionEvents() throws Exception {
        long size = artifact("old", "1.0-1");
        artifact("kept", "1.0-2");
        artifact("new", "1.0-3");
        db.update("INSERT INTO spk_package_retention(package_id,enabled,keep_history,last_run_at,last_deleted,last_failed) VALUES ('demo',0,0,'2024-01-01T00:00:00Z',1,1)");
        db.update("INSERT INTO spk_dsm_acceptance_sources VALUES ('demo','dummy','kept',?)",
            System.currentTimeMillis() + 60000);
        db.update("INSERT INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at) VALUES ('removed','demo','1.0-0','noarch','demo','sha',79,'PURGED','2023-01-01')");
        db.update("INSERT INTO spk_publication_events VALUES ('purged','removed','PURGING','PURGED','system:repository-retention','2024-01-01T00:00:10Z')");
        mvc.perform(get(BASE + "/preview/demo").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.count").value(1))
            .andExpect(jsonPath("$.data.sizeBytes").value((int) size))
            .andExpect(jsonPath("$.data.items[0].id").value("old"));
        assertEquals(79L,
            service.report().policies().getFirst().deletedBytes());
        db.update("UPDATE spk_package_retention SET last_deleted=2 WHERE package_id='demo'");
        sql.clearCache();
        assertNull(service.report().policies().getFirst().deletedBytes());
        assertEquals(size, Files.size(root.resolve("artifacts/old.spk")));
        assertEquals(3,
            db.queryForObject("SELECT COUNT(*) FROM spk_artifacts WHERE state='PUBLISHED'",
                Integer.class));
    }

    @Test
    void enforcesAdminCsrfIntegerRevisionAndUsesExistingAlerts() throws Exception {
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/preview/demo")).andExpect(status().isUnauthorized());
        mvc.perform(put(BASE + "/thresholds").session(session)).andExpect(status().isForbidden());
        mvc.perform(save("-1")).andExpect(status().isBadRequest());
        mvc.perform(save("1.5")).andExpect(status().isBadRequest());
        mvc.perform(save("4"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(save("5")).andExpect(status().isConflict());
        monitor.report("test-worker",
            new Check(State.READY, 100L, 20L, 500L, 100L));
        assertTrue(service
                .report()
                .nodes()
                .stream()
                .anyMatch(n -> n.name().equals("test-worker") && n.low()));
        assertTrue(settings
                .warnings()
                .stream()
                .anyMatch(w ->
                        w.project().equals("Worker test-worker") &&
                        w.kind().equals("CACHE_LOW")));
    }

    @Test
    void authenticatedDockerUsageKeepsTheSamplingTimeAndNeverAddsToPlatformTotals() throws Exception {
        String path = "/api/worker/builds/preflight";
        String worker = "spk-worker";
        String key = "0123456789abcdef".repeat(4);
        mvc.perform(post(path).param("state", "READY")).andExpect(status().isUnauthorized());
        mvc.perform(post(path)
                .with(httpBasic(worker, key))
                .param("state", "READY")
                .param("dockerStatus", "READY")
                .param("dockerEngine", SHA)
                .param("dockerImageBytes", "456")
                .param("dockerCacheBytes", "123")
                .param("dockerReclaimableBytes", "0")).andExpect(status().isOk());
        StorageReportDto.Docker sample = sample(worker);
        assertEquals(456L, sample.imageBytes());
        assertEquals(123L, sample.cacheBytes());
        assertEquals(0L, sample.reclaimableBytes());
        assertFalse(sample.stale());
        assertFalse(service
                .report()
                .usage()
                .stream()
                .anyMatch(row -> row.kind().equals("DOCKER")));
        mvc.perform(get(BASE).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.nodes[?(@.name=='spk-worker')].docker.engine").value(SHA));
        mvc.perform(post(path)
                .with(httpBasic(worker, key))
                .param("state", "READY")
                .param("dockerStatus", "DEFERRED")).andExpect(status().isOk());
        assertEquals(sample, sample(worker));
        mvc.perform(post(path)
                .with(httpBasic(worker, key))
                .param("state", "READY")
                .param("dockerStatus", "READY")
                .param("dockerEngine", SHA)
                .param("dockerImageBytes", "100")
                .param("dockerCacheBytes", "50")
                .param("dockerReclaimableBytes", "51")).andExpect(status().isBadRequest());
        mvc.perform(post(path)
                .with(httpBasic(worker, key))
                .param("state", "READY")
                .param("dockerStatus", "TIMEOUT")
                .param("dockerEngine", "raw-engine-id")).andExpect(status().isBadRequest());
        assertEquals(sample, sample(worker));
        mvc.perform(post(path)
                .with(httpBasic(worker, key))
                .param("state", "READY")
                .param("dockerStatus", "TIMEOUT")).andExpect(status().isOk());
        assertEquals(DockerStatus.TIMEOUT, sample(worker).status());
        assertNull(sample(worker).cacheBytes());
        assertEquals(State.READY, monitor.status().check().state());
        mvc.perform(post(path).with(httpBasic(worker, key)).param("state", "READY")).andExpect(status().isOk());
        assertNull(sample(worker));
    }

    private StorageReportDto.Docker sample(String worker) {
        return service
            .report()
            .nodes()
            .stream()
            .filter(node -> node.name().equals(worker))
            .findFirst()
            .orElseThrow()
            .docker();
    }

    @Test
    void localPreflightAcceptsLegacyAndNewReportsWithoutPublishingRawData() throws Exception {
        ObjectMapper json = new ObjectMapper();
        Check legacy = json.readValue("{\"state\":\"READY\"}", Check.class);
        assertTrue(legacy.valid());
        assertNull(legacy.docker());
        Check check = json.readValue("""
            {"state":"READY","docker":{"status":"READY","engine":"%s","imageBytes":0,"cacheBytes":123}}
            """.formatted(SHA),
            Check.class);
        assertTrue(check.valid());
        assertFalse(json.writeValueAsString(check).contains(SHA));
        monitor.report("local", check);
        assertEquals(123L, sample("local").cacheBytes());
        assertNull(sample("local").reclaimableBytes());
    }

    @Test
    void staleWorkerIsRetainedAsHistoryButDoesNotTriggerAnAlert() {
        StorageMonitor probe = new StorageMonitor();
        BuildEnvironmentMonitor local = new BuildEnvironmentMonitor() {
            @Override
            public DockerObservation docker(String name) {
                return new DockerObservation(new DockerUsage(DockerStatus.READY, SHA, 123L, 10L, 1L),
                    1L);
            }

            @Override
            public List<Worker> workers() {
                return List.of(new Worker("old",
                        1,
                        1,
                        60,
                        1,
                        1,
                        1L,
                        "离线",
                        null,
                        null,
                        false,
                        "x86_64",
                        "linux/amd64",
                        new Check(State.DISK_LOW, 1L, 10L, null, null),
                        1L,
                        null,
                        List.of()));
            }
        };
        ReflectionTestUtils.setField(probe, "workers", local);
        StorageReportDto.Node node = probe
            .nodes(new StorageReportDto.Thresholds(2, 10, 1))
            .getFirst();
        assertTrue(node.stale());
        assertFalse(node.low());
        assertEquals(1L, node.freeBytes());
        assertTrue(node.docker().stale());
        assertEquals(10L, node.docker().cacheBytes());
    }

    private MockHttpServletRequestBuilder save(String value) {
        return put(BASE + "/thresholds")
            .session(session)
            .cookie(token)
            .header("X-XSRF-TOKEN", token.getValue())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"volumeGib\":" + value + ",\"workerGib\":3,\"revision\":0}");
    }

    private Usage usage(StorageReportDto report, String kind) {
        return report
            .usage()
            .stream()
            .filter(item -> kind.equals(item.kind()))
            .findFirst()
            .orElseThrow();
    }

    private void task(String id) {
        db.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES (?,?,'example','TAG','main','main')",
            id,
            id);
        db.update("INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,lease_id) VALUES (?,?,'demo','TAG','tag','sha',?,'SUCCEEDED','2024-01-01',?)",
            id,
            id,
            "sha256:" + SHA,
            "worker~" + id);
        db.update("INSERT INTO spk_build_attempt_claims VALUES (?,?,100,0)",
            id,
            id);
        db.update("INSERT INTO spk_attempt_policy VALUES (?,?,0,20,200,'{}')",
            id,
            "node-" + id);
    }

    private long artifact(String id, String version) throws IOException {
        Path path = root.resolve("artifacts/" + id + ".spk");
        String info = """
        package="demo"
        arch="noarch"
        version="%s"
        os_min_ver="7.0-40000"
        """.formatted(version);
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(Files.newOutputStream(path))) {
            entry(tar, "INFO", info.getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", new byte[] { 1 });
        }
        db.update("INSERT INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at) VALUES (?,'demo',?,'noarch','demo',?,?,'PUBLISHED','2020-01-01')",
            id,
            version,
            DigestUtils.sha256Hex(Files.readAllBytes(path)),
            Files.size(path));
        db.update("INSERT INTO spk_publication_events VALUES (?,?,'APPROVED','PUBLISHED','test','2020-01-01T00:00:00Z')",
            id,
            id);
        return Files.size(path);
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws IOException {
        TarArchiveEntry item = new TarArchiveEntry(name);
        item.setSize(data.length);
        tar.putArchiveEntry(item);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}

package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.WorkerPoolDemand;
import com.morningtider.spk.build.component.WorkerPoolDemand.Forecast;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 使用真实的队列、租约和资源预留验证实例池的只读预估与实际领取一致。
 */
@SpringBootTest(properties = {
        "platform.admin-password=admission-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example",
    })
class WorkerPoolDemandTest {

    private static final long GIB = 1L << 30;
    private static final String HOST = "a".repeat(64);
    private static final String PLATFORM = "linux/amd64";
    private static final String WORKER = "pool-member";
    private static final BuildCapacity CAPACITY = new BuildCapacity(1,
        3600,
        2,
        6,
        "native",
        true,
        "x86_64",
        PLATFORM);

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private BuildEnvironmentMonitor monitor;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private BuildTaskMapper mapper;

    @Resource
    private BuildImageService images;

    @Resource
    private PlatformSettingsService policies;

    @Resource
    private ObjectMapper json;

    @Resource
    private WorkerPoolDemand demand;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("pool.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void clear() throws Exception {
        jdbc.update("DELETE FROM spk_build_tasks");
        jdbc.update("DELETE FROM spk_build_image_preparations");
        limits(true, 4, 2);
    }

    private void limits(boolean enabled,
        int global,
        int perHost) throws Exception {
        ObjectNode policy = json.valueToTree(policies.automation());
        policy
            .put("resourceScheduling", enabled)
            .put("maxConcurrentBuilds", global)
            .put("maxBuildsPerHost", perHost);
        policies.saveAutomation(json.treeToValue(policy, AutomationSettings.class),
            "test");
    }

    private String queue() {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO spk_build_tasks
            (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
            VALUES (?, 'project', 'example.com', 'TAG', 'v1', ?, 'image', 'QUEUED', ?)
            """,
            id,
            "0".repeat(40),
            Instant.now().toString());
        return id;
    }

    private Check sample(int cpu, long dockerUsed) {
        Resources resources = new Resources(HOST,
            "linux",
            8,
            cpu,
            16 * GIB,
            12 * GIB,
            100 * GIB,
            8,
            10 * GIB,
            dockerUsed,
            10,
            null,
            null);
        return new Check(State.READY,
            80 * GIB,
            2 * GIB,
            null,
            null,
            null,
            resources);
    }

    private Check ready() {
        return sample(15, 0);
    }

    private Forecast predict(List<String> active, Set<String> excluded) {
        return demand.forecast(active,
            HOST,
            excluded,
            System.currentTimeMillis(),
            ready(),
            CAPACITY,
            20,
            true,
            false);
    }

    private void occupy() {
        queue();
        monitor.report(WORKER, ready());
        assertNotNull(tasks.claim(true,
                true,
                20,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                WORKER,
                PLATFORM));
    }

    @Test
    void startsFromZeroWithDefaultLimitsWithoutCreatingAMonitorEntry() throws Exception {
        limits(false, 1, 1);
        int nodes = monitor.workers().size();
        assertNull(predict(List.of(), Set.of()).taskKey());
        String key = "build:" + queue();
        assertEquals(key, predict(List.of(), Set.of()).taskKey());
        assertEquals(nodes, monitor.workers().size());
        assertEquals("QUEUED",
            jdbc.queryForObject("SELECT state FROM spk_build_tasks",
                String.class));
        long now = System.currentTimeMillis();
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    now,
                    null,
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    now,
                    sample(95, 0),
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    now,
                    sample(15, 9 * GIB),
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
        assertNull(demand
                .forecast(List.of(),
                    "b".repeat(64),
                    Set.of(),
                    now,
                    ready(),
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
    }

    @Test
    void requiresABusyPoolAndMatchingBacklogWithoutReleasingLeases() throws Exception {
        occupy();
        List<String> active = List.of(WORKER);
        assertNull(predict(active, Set.of()).taskKey());
        String key = "build:" + queue();
        assertEquals(key, predict(active, Set.of()).taskKey());
        assertNull(predict(active, Set.of(key)).taskKey());
        assertNull(predict(List.of(WORKER, "still-starting"), Set.of()).taskKey());
        long now = System.currentTimeMillis();
        assertNull(demand
                .forecast(active,
                    HOST,
                    Set.of(),
                    now,
                    sample(15, 8 * GIB),
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
        limits(false, 4, 2);
        assertNull(predict(active, Set.of()).taskKey());
        limits(true, 1, 1);
        assertTrue(predict(active, Set.of()).reason().contains("全局"));
        assertNull(predict(List.of(), Set.of()).taskKey());
        assertNull(demand.capacityBlock(HOST, ready(), now));
        assertNotNull(demand.capacityBlock(HOST, sample(91, 0), now));
        limits(true, 4, 1);
        assertTrue(predict(active, Set.of()).reason().contains("本机"));
        jdbc.update("UPDATE spk_build_tasks SET state='CANCELLING' WHERE state='RUNNING'");
        assertTrue(demand.busy(WORKER, now));
        jdbc.update("UPDATE spk_build_tasks SET lease_until=1 WHERE state='CANCELLING'");
        assertFalse(demand.busy(WORKER, now));
        assertNull(predict(active, Set.of()).taskKey());
    }

    @Test
    void pendingStartsShareGlobalCapacityAcrossPools() throws Exception {
        limits(false, 1, 1);
        String first = "build:" + queue();
        String second = "build:" + queue();
        Set<String> reserved = Set.of(first);
        assertNull(predict(List.of(), reserved).taskKey());
        limits(true, 2, 2);
        assertEquals(second, predict(List.of(), reserved).taskKey());
        monitor.report(WORKER, ready());
        assertNotNull(tasks.claim(true,
                true,
                20,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                WORKER,
                PLATFORM));
        String pending = "build:" + queue();
        assertNull(predict(List.of(WORKER), Set.of(pending)).taskKey());
        assertNotNull(predict(List.of(WORKER), Set.of()).taskKey());
    }

    @Test
    void onlySkipsHeavyPrewarmWhenAdmissionAlsoChecksResources() throws Exception {
        limits(false, 1, 1);
        images.enqueue("registry.example/worker@sha256:" + "e".repeat(64),
            PLATFORM);
        String key = "build:" + queue();
        Check limited = new Check(State.READY,
            2 * GIB + GIB / 2,
            2 * GIB,
            null,
            null,
            null,
            ready().resources());
        long now = System.currentTimeMillis();
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    now,
                    limited,
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
        limits(true, 1, 1);
        assertEquals(key,
            demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    now,
                    limited,
                    CAPACITY,
                    20,
                    true,
                    false)
                .taskKey());
    }

    @Test
    void olderPoolsSkipWheelInputsButCanStillClaimOrdinaryQueuedWork() {
        String task = queue();
        jdbc.update("""
            INSERT INTO spk_build_pipeline_revisions
              (id,project_id,template,image,work_directory,artifact_path,package_info,service_script,schema_version)
            VALUES ('wheel','project','application','image','.','dist','','',20)
            """);
        jdbc.update("""
            INSERT INTO spk_build_pipeline_stages
              (revision_id,position,name,image,work_directory,command,artifact_path)
            VALUES ('wheel',0,'compile','image','.',?,'dist')
            """,
            "# sspks-cache=project\n# spk:python-wheels 3.12 lib==1.0\nmake");
        jdbc.update("INSERT INTO spk_build_stage_buildkit(revision_id,position) VALUES('wheel',0)");
        jdbc.update("UPDATE spk_build_tasks SET pipeline_revision_id='wheel' WHERE id=?",
            task);
        assertNull(predict(List.of(), Set.of()).taskKey());
        assertEquals("build:" + task,
            demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    System.currentTimeMillis(),
                    ready(),
                    CAPACITY,
                    20,
                    true,
                    true)
                .taskKey());
        assertEquals("build:" + queue(),
            predict(List.of(), Set.of()).taskKey());
    }

    @Test
    void matchesArchitectureScriptProtocolQueueAgeAndAllPages() {
        for (int i = 0; i < 33; i++) queue();
        jdbc.update("UPDATE spk_build_tasks SET queued_at='2000-01-01T00:00:00Z'");
        mapper.saveTarget(queue(), "linux/arm64");
        assertNull(predict(List.of(), Set.of()).taskKey());
        String script = queue();
        jdbc.update("INSERT INTO spk_build_scripts VALUES (?, 'image', '/', 'true')",
            script);
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    System.currentTimeMillis(),
                    ready(),
                    CAPACITY,
                    0,
                    false,
                    false)
                .taskKey());
        assertEquals("build:" + script, predict(List.of(), Set.of()).taskKey());
        assertEquals(35,
            jdbc.queryForObject("SELECT count(*) FROM spk_build_tasks WHERE state='QUEUED'",
                Integer.class));
    }

    @Test
    void respectsOfflineImagesAndSinglePrewarmSlotIncludingExpiredLeases() throws Exception {
        Files.createDirectories(storage.resolve("images"));
        String id = images
            .importArchive(new ByteArrayInputStream(new byte[1024]),
                1024,
                "sha256:" + "b".repeat(64),
                PLATFORM)
            .id();
        assertNull(demand
                .forecast(List.of(),
                    HOST,
                    Set.of(),
                    System.currentTimeMillis(),
                    ready(),
                    CAPACITY,
                    20,
                    false,
                    false)
                .taskKey());
        assertEquals("image:" + id, predict(List.of(), Set.of()).taskKey());
        assertNull(predict(List.of(), Set.of("image:" + id)).taskKey());
        monitor.report(WORKER, ready());
        assertNotNull(images.claim(true, WORKER, PLATFORM));
        assertTrue(demand.busy(WORKER, System.currentTimeMillis()));
        String next = images
            .enqueue("registry.example/worker@sha256:" + "d".repeat(64),
                PLATFORM)
            .id();
        assertNull(predict(List.of(WORKER), Set.of()).taskKey());
        String build = queue();
        assertEquals("build:" + build,
            predict(List.of(WORKER), Set.of()).taskKey());
        jdbc.update("UPDATE spk_build_image_preparations SET lease_until=1 WHERE state='RUNNING'");
        assertFalse(demand.busy(WORKER, System.currentTimeMillis()));
        assertEquals("image:" + next, predict(List.of(), Set.of()).taskKey());
        assertEquals("RUNNING",
            jdbc.queryForObject("SELECT state FROM spk_build_image_preparations WHERE id=?",
                String.class,
                id));
    }
}

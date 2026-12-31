package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 使用真实 WAL 数据库并发领取，验证各台机器的预留、限流及过期回收。 */
@SpringBootTest(properties = {
        "platform.admin-password=admission-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example",
    })
class BuildAdmissionTest {

    private static final long GIB = 1L << 30;

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private BuildEnvironmentMonitor monitor;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private BuildImageService images;

    @Resource
    private PlatformSettingsService policies;

    @Resource
    private ObjectMapper json;

    @Resource
    private BuildAdmission admission;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("worker.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void configure() throws Exception {
        jdbc.update("DELETE FROM spk_build_tasks");
        jdbc.update("DELETE FROM spk_build_image_preparations");
        ObjectNode policy = json.valueToTree(policies.automation());
        policy
            .put("resourceScheduling", true)
            .put("maxConcurrentBuilds", 4)
            .put("maxBuildsPerHost", 2);
        policies.saveAutomation(json.treeToValue(policy, AutomationSettings.class),
            "test");
        seed(8);
    }

    private void seed(int count) {
        for (int i = 0; i < count; i++) {
            jdbc.update("""
                INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
                VALUES (?, 'project', 'example.com', 'TAG', 'v1', ?, 'image', 'QUEUED', ?)
                """,
                UUID.randomUUID().toString(),
                "0".repeat(40),
                Instant.now().toString());
        }
    }

    private void report(String worker,
        String host,
        int cpu,
        long available,
        long dockerUsed) {
        Resources sample = new Resources(host.repeat(64),
            "linux",
            8,
            cpu,
            16 * GIB,
            available,
            100 * GIB,
            8,
            10 * GIB,
            dockerUsed,
            10,
            null,
            null);
        monitor.report(worker,
            new Check(State.READY, 80 * GIB, 2 * GIB, null, null, null, sample));
    }

    private BuildClaimDto claim(String worker) {
        return tasks.claim(true,
            true,
            20,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            worker,
            "linux/amd64");
    }

    private BuildEnvironmentMonitor.Scheduling status(String worker) {
        return monitor
            .workers()
            .stream()
            .filter(item -> item.name().equals(worker))
            .findFirst()
            .orElseThrow()
            .scheduling();
    }

    @Test
    void resourcePressureDefersTheWholeHostButOnlyUntilTheNextHealthyWindow() throws Exception {
        report("initial", "a", 10, 12 * GIB, GIB);
        report("sibling", "a", 10, 12 * GIB, GIB);
        report("alternate", "b", 10, 12 * GIB, GIB);
        for (String candidate : List.of("alternate", "sibling")) {
            jdbc.update("DELETE FROM spk_build_tasks");
            seed(1);
            BuildClaimDto claim = claim("initial");
            String id = claim.task().id();
            tasks.reserveExecution(claim.leaseId());
            tasks.finish(id,
                claim.leaseId(),
                null,
                "resource-exhausted",
                List.of("claimed:0", "fetch-source:1", "resource-exhausted:2"),
                null,
                null,
                null,
                null,
                null);
            assertTrue(tasks.unstartedPreparation(tasks.progress(id).task()));
            tasks.retry(id);
            assertNull(claim("sibling"));
            assertTrue(status("sibling").reason().contains("其他宿主"));
            if ("sibling".equals(candidate)) {
                jdbc.update("UPDATE spk_build_tasks SET queued_at=? WHERE id=?",
                    Instant.now().minusSeconds(31).toString(),
                    id);
                report(candidate, "a", 10, 0, GIB);
                assertNull(claim(candidate));
                report(candidate, "a", 10, 12 * GIB, GIB);
            }
            assertEquals(id, claim(candidate).task().id());
            assertNull(claim("initial"));
        }
    }

    @Test
    void concurrentWorkersShareHostAndGlobalCapacity() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<BuildClaimDto>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                String name = "node-" + i;
                report(name, i < 4 ? "a" : "b", 15, 12 * GIB, GIB);
                results.add(pool.submit(() -> {
                        start.await();
                        return claim(name);
                    }));
            }
            start.countDown();
            int n = 0;
            for (Future<BuildClaimDto> result : results) {
                if (result.get() != null) n++;
            }
            assertEquals(4, n);
        }
        assertEquals(List.of(2, 2),
            jdbc.queryForList("SELECT count(*) FROM spk_build_reservations GROUP BY host_id",
                Integer.class));
        report("third", "c", 10, 12 * GIB, 0);
        assertNull(claim("third"));
        assertTrue(status("third").reason().contains("全局"));
    }

    @Test
    void pausesAndResumesWithoutExpiringPendingOrActiveTasks() {
        String name = "cold-worker";
        assertNull(claim(name));
        report(name, "c", 90, 10 * GIB, 0);
        assertNull(claim(name));
        assertTrue(status(name).reason().contains("CPU"));
        report(name, "c", 10, 2 * GIB, 0);
        assertNull(claim(name));
        report(name, "c", 10, 10 * GIB, 9 * GIB);
        assertNull(claim(name));
        report(name, "c", 10, 10 * GIB, 0);
        BuildClaimDto first = claim(name);
        assertNotNull(first);
        assertNull(claim(name));
        report("next", "c", 15, 10 * GIB, 8 * GIB);
        assertNull(claim("next"));
        assertEquals(GIB, status("next").reservedMemoryBytes());
        jdbc.update("UPDATE spk_build_tasks SET state='CANCELLING' WHERE id=?",
            first.task().id());
        assertNull(claim("next"));
        jdbc.update("UPDATE spk_build_tasks SET lease_until=1 WHERE id=?",
            first.task().id());
        assertNotNull(claim("next"));
    }

    @Test
    void learnsOnlyFromMatchingLeasesAndSkipsOverweightCandidates() {
        seed(32);
        report("history", "d", 10, 12 * GIB, 0);
        BuildClaimDto first = claim("history");
        Resources sample = new Resources("d".repeat(64),
            "linux",
            8,
            35,
            16 * GIB,
            10 * GIB,
            100 * GIB,
            8,
            10 * GIB,
            4 * GIB,
            20,
            3 * GIB,
            1800);
        admission.sample(first.task().id(), "wrong", sample);
        assertNull(jdbc.queryForObject("SELECT peak_memory FROM spk_build_reservations",
                Long.class));
        admission.sample(first.task().id(), first.leaseId(), sample);
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED', lease_id=NULL WHERE id=?",
            first.task().id());
        report("history", "d", 10, 4 * GIB, 0);
        assertNull(claim("history"));
        assertTrue(status("history").taskMemoryBytes() > 3 * GIB);
        assertEquals(1800, status("history").taskCpuMillis());
        jdbc.update("UPDATE spk_build_tasks SET image='light' WHERE id=(SELECT id FROM spk_build_tasks WHERE state='QUEUED' ORDER BY queued_at DESC, id DESC LIMIT 1)");
        assertEquals("light", claim("history").task().image());
    }

    @Test
    void imagePrewarmAndBuildCompeteForSameHost() {
        report("prewarm", "e", 10, 8 * GIB, 0);
        images.enqueue("registry.example/worker@sha256:" + "b".repeat(64),
            "linux/amd64");
        assertNotNull(images.claim(true, "prewarm", "linux/amd64"));
        assertNull(claim("prewarm"));
        report("builder", "e", 10, 8 * GIB, 0);
        assertNotNull(claim("builder"));
        report("waiting", "e", 10, 8 * GIB, 0);
        assertNull(claim("waiting"));
        assertEquals(2, status("waiting").hostRunning());
    }

    @Test
    void measuredUsageCountsOnlyOnceAndOnlyWhenFresh() {
        report("running", "f", 10, 8 * GIB, 0);
        BuildClaimDto first = claim("running");
        Resources sample = new Resources("f".repeat(64),
            "linux",
            8,
            20,
            16 * GIB,
            8 * GIB,
            100 * GIB,
            8,
            10 * GIB,
            8 * GIB,
            20,
            GIB,
            600);
        admission.sample(first.task().id(), first.leaseId(), sample);
        report("second", "f", 10, 8 * GIB, 8 * GIB);
        jdbc.update("UPDATE spk_build_tasks SET image='other' WHERE state='QUEUED'");
        assertNotNull(claim("second"));
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE image='other' AND state='RUNNING'");
        jdbc.update("UPDATE spk_build_reservations SET sampled_at=1");
        assertNull(claim("second"));
    }

    @Test
    void firstMacBuildMayReuseResidentVmButTwoHeavyBuildsMustWait() {
        Resources measured = new Resources("c".repeat(64),
            "macos",
            8,
            15,
            16 * GIB,
            5 * GIB,
            100 * GIB,
            8,
            10 * GIB,
            GIB,
            15,
            null,
            null);
        Check check = new Check(State.READY,
            80 * GIB,
            2 * GIB,
            null,
            null,
            null,
            measured);
        monitor.report("mac-1", check);
        monitor.report("mac-2", check);
        assertNotNull(claim("mac-1"));
        jdbc.update("UPDATE spk_build_reservations SET peak_memory=?", 4 * GIB);
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED', lease_id=NULL WHERE state='RUNNING'");
        assertNotNull(claim("mac-1"));
        assertTrue(status("mac-1").taskMemoryBytes() > 4 * GIB);
        assertNull(claim("mac-2"));
        assertTrue(status("mac-2").reason().contains("内存"));
    }
}

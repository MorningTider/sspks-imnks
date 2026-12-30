package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildImageLifecycleService;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Command;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.ContainerDetail;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Image;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Project;
import com.morningtider.spk.build.vo.BuildImageLifecycleVo.Request;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 通过真实数据库验证镜像保护、执行授权和 Worker 回执，不调用 Docker。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=lifecycle-test",
        "platform.local-build.enabled=false",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@AutoConfigureMockMvc
@Transactional
class BuildImageLifecycleTest {

    private static final String ID = "sha256:" + "f".repeat(64);
    private static final String HOST = "b".repeat(64);
    private final String pool = UUID.randomUUID().toString();
    private final long last =
        System.currentTimeMillis() - Duration.ofDays(8).toMillis();

    @Resource
    private BuildImageLifecycleService service;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private SqlSessionTemplate session;

    @Resource
    private MockMvc mvc;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO spk_worker_pools(pool,host_id,last_seen) VALUES(?,?,?)",
            pool,
            HOST,
            System.currentTimeMillis());
        jdbc.update("INSERT INTO spk_worker_pool_runtime(pool) VALUES(?)",
            pool);
        for (String id : List.of("alpha", "beta")) {
            jdbc.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES(?,?,'repo','RELEASE','','')",
                id,
                id);
        }
    }

    private String inventory(String status, boolean managed, long age) {
        return """
        {"sampledAt":%d,"status":"%s","cacheBytes":80,"containers":[],"images":[{
        "imageId":"%s","reference":"%s","managed":%s,"bytes":2048,"backupBytes":0,
        "projectIds":["alpha"],"lastUsedAt":%d}]}
        """.formatted(System.currentTimeMillis(), status, ID, ID, managed, age);
    }

    private Image image() {
        return service
            .overview()
            .images()
            .stream()
            .filter(item -> ID.equals(item.image()))
            .findFirst()
            .orElseThrow();
    }

    private Request request() {
        return new Request(ID, ID, last);
    }

    private String packed(String body) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (GZIPOutputStream stream = new GZIPOutputStream(buffer)) {
            stream.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return ("gzip:" + Base64.getEncoder().encodeToString(buffer.toByteArray()));
    }

    @Test
    void readsAllImageBatchesAndRejectsMissingOrCorruptData() throws IOException {
        String projects = IntStream.range(0, 40)
            .mapToObj(n -> "\"project" + n + "\"")
            .collect(Collectors.joining(","));
        String extra = IntStream.range(0, 200)
            .mapToObj(n ->
                """
                ,{"imageId":"sha256:%064x","reference":"sha256:%064x","managed":false,"bytes":1,"backupBytes":1,
                  "projectIds":[%s],"lastUsedAt":%d}
                """.formatted(n, n, projects, last))
            .collect(Collectors.joining());
        String sample = inventory("READY", true, last).trim();
        String encoded = packed(sample.substring(0, sample.length() - 2) + extra + "]}");
        service.report(pool, HOST, encoded, null);
        assertEquals(200L, project("project39").imageBytes());
        assertEquals(200L, project("project39").backupBytes());
        assertTrue(image().eligible());
        assertNull(service.report(pool,
                HOST,
                encoded.substring(0, encoded.length() - 10),
                null));
        assertNull(project("alpha").imageBytes());
        assertThrows(BuildException.class, () ->
            service.reclaim(request(), "admin"));
    }

    @Test
    void aggregatesHostCopiesWithoutChargingOtherHostsProjects() {
        String host = "c".repeat(64);
        String second = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO spk_worker_pools(pool,host_id,last_seen) VALUES(?,?,?)",
            second,
            host,
            System.currentTimeMillis());
        jdbc.update("INSERT INTO spk_worker_pool_runtime(pool) VALUES(?)",
            second);
        service.report(pool, HOST, inventory("READY", true, last), null);
        assertFalse(image().eligible());
        String sample = inventory("READY", true, last)
            .replace("alpha", "beta")
            .replace("2048", "4096");
        service.report(second, host, sample, null);
        assertEquals(2, image().projects());
        assertEquals(6144L, image().bytes());
        assertEquals(2048L, project("alpha").imageBytes());
        assertEquals(4096L, project("beta").imageBytes());
        assertFalse(image().eligible());
        assertTrue(image().protectedBy().contains("多个主机报告相同镜像"));
    }

    @Test
    void protectsBuilderAndLegacyProjectHistoryOnlyOnAffectedImages() {
        for (String field : List.of("builder", "incompleteHistory")) {
            String sample = inventory("READY", true, last).replace("\"managed\":true",
                "\"managed\":true,\"" + field + "\":true");
            service.report(pool, HOST, sample, null);
            assertFalse(image().eligible());
            assertEquals(2048L, project("alpha").imageBytes());
            assertEquals("READY",
                service.overview().pools().getFirst().status());
        }
    }

    private Project project(String id) {
        return service
            .overview()
            .projects()
            .stream()
            .filter(row -> row.projectId().equals(id))
            .findFirst()
            .orElseThrow();
    }

    private void pin(String project, String revision) {
        jdbc.update("""
            INSERT INTO spk_build_pipeline_revisions(id,project_id,template,image,work_directory,artifact_path,package_info,service_script)
            VALUES(?,?,'script',?,'.','app','info','start')
            """,
            revision,
            project,
            ID);
        jdbc.update("""
            INSERT INTO spk_build_pipeline_stages(revision_id,position,name,image,work_directory,command,artifact_path)
            VALUES(?,0,'script',?,'.','echo hi','app')
            """,
            revision,
            ID);
        jdbc.update("INSERT INTO spk_build_stage_toolchains VALUES(?,0,'script','linux/amd64;bash=5.2.0')",
            revision);
    }

    @Test
    void countsAllLocksAndClassifiesCurrentAndDeletedWithoutErasingHistory() {
        pin("alpha", "old");
        pin("alpha", "new");
        pin("beta", "shared");
        jdbc.update("""
            INSERT INTO upstream_workflows VALUES('alpha',0,'revision','[{"kind":"BUILD_APPLICATION","value":"new"}]')
            """);
        jdbc.update("DELETE FROM upstream_projects WHERE id='beta'");
        assertEquals(List.of("PROJECT_DELETED", "CURRENT", "HISTORY"),
            pipelines
                .recentToolchains()
                .stream()
                .map(item -> item.status())
                .toList());
        assertEquals(3, image().locks());
        assertEquals(1, image().currentLocks());
        assertEquals(2, image().projects());
        jdbc.update("DELETE FROM upstream_workflows");
        // 直接写入测试夹具后，清除当前事务的 MyBatis 一级缓存。
        session.clearCache();
        assertEquals("WORKFLOW_DELETED",
            pipelines.recentToolchains().get(1).status());
        service.report(pool, HOST, inventory("READY", true, last), null);
        assertFalse(image().eligible());
    }

    @Test
    void onlyFreshUnreferencedManagedImagesCanBeClaimedOnce() throws Exception {
        String sample = inventory("READY", true, last);
        assertNull(service.report(pool, HOST, sample, null));
        assertTrue(image().eligible());
        mvc.perform(post("/api/admin/build-images/lifecycle/reclaim")
                .with(csrf())
                .with(user("reader"))
                .contentType("application/json")
                .content("{}")).andExpect(status().isForbidden());
        assertThrows(BuildException.class, () ->
            service.reclaim(new Request(ID, ID, last + 1), "user"));
        assertEquals("QUEUED", service.reclaim(request(), "admin").state());
        assertThrows(BuildException.class, () ->
            service.reclaim(request(), "admin"));
        Command command = service.report(pool, HOST, sample, null);
        assertEquals(ID, command.imageId());
        assertEquals(last, command.lastUsedAt());
        assertNull(service.report(pool, HOST, sample, null));
        String result = """
        {"state":"SUCCEEDED","imageId":"%s","id":"%s"}
        """.formatted(ID, command.id());
        service.report(pool, HOST, sample, result);
        assertEquals("SUCCEEDED", image().state());
        assertFalse(image().eligible());
    }

    @Test
    void onDispatchRechecksReferencesIntroducedAfterAdministratorConfirmation() {
        String sample = inventory("READY", true, last);
        service.report(pool, HOST, sample, null);
        service.reclaim(request(), "admin");
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES('run','alpha','history',?,'{}','FAILED',0,1,1)
            """,
            "[{\"settings\":{\"script\":{\"image\":\"" + ID + "\"}}}]");
        assertNull(service.report(pool, HOST, sample, null));
        assertEquals("BLOCKED", image().state());
        assertFalse(image().eligible());
    }

    @Test
    void protectsIndirectCandidateAndFrozenTaskAndMeasuresLeftoverContainers() {
        String other = "sha256:" + "c".repeat(64);
        String sample = inventory("READY", true, last);
        service.report(pool, HOST, sample, null);
        jdbc.update("""
            INSERT INTO spk_project_environment_policies
            VALUES('alpha',1,1,?,?,0,'admin',1)
            """,
            other,
            "[\"" + ID + "\"]");
        assertFalse(image().eligible());
        jdbc.update("DELETE FROM spk_project_environment_policies");
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES('job','alpha','repo','TAG','tag','commit',?,'RUNNING','now')
            """,
            other);
        jdbc.update("INSERT INTO spk_task_environment_plans VALUES('job',?)",
            "{\"candidates\":[\"" + ID + "\"]}");
        session.clearCache();
        assertEquals(1, image().activeTasks());
        jdbc.update("UPDATE spk_build_tasks SET state='FAILED'");
        session.clearCache();
        assertEquals(0, image().activeTasks());
        assertFalse(image().eligible());
        String container = """
        {"id":"%s","projectId":"alpha","taskId":"job","role":"step","state":"exited","imageId":"%s"}
        """.formatted("a".repeat(64), ID);
        service.report(pool,
            HOST,
            inventory("READY", true, last).replace("\"containers\":[]",
                "\"containers\":[" + container + "]"),
            null);
        Project alpha = project("alpha");
        assertEquals(1, alpha.tasks());
        assertEquals(1, alpha.containers());
        assertEquals(1, alpha.residualContainers());
        assertEquals(0, alpha.runningContainers());
        assertEquals(2048L, alpha.imageBytes());
        assertEquals(List.of(new ContainerDetail("a".repeat(64), ID, "exited", "step", "job")),
            alpha.containerDetails());
        assertTrue(project("beta").containerDetails().isEmpty());
        assertNull(alpha.cacheHits());
        assertNull(alpha.cacheMisses());
    }

    @Test
    void groupsCacheEvidenceOncePerTaskWithoutTreatingMissingSamplesAsZero() {
        jdbc.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES ('one','alpha','repo','TAG','tag','first',?,'SUCCEEDED','now'),
                   ('two','alpha','repo','TAG','tag','second',?,'FAILED','now'),
                   ('three','beta','repo','TAG','tag','third',?,'SUCCEEDED','now')
            """,
            ID,
            ID,
            ID);
        jdbc.update("INSERT INTO spk_task_environment_plans VALUES('one',?)",
            "{\"candidates\":[\"sha256:" + "c".repeat(64) + "\"]}");
        jdbc.update("""
            INSERT INTO spk_build_log_metrics(task_id, hits, total) VALUES ('one',2,5),('two',1,2),('three',0,0)
            """);
        service.report(pool, HOST, inventory("UNAVAILABLE", false, last), null);
        Project alpha = project("alpha");
        assertEquals(3L, alpha.cacheHits());
        assertEquals(4L, alpha.cacheMisses());
        assertNull(alpha.containerDetails());
        assertNull(project("beta").cacheHits());
        assertNull(project("beta").cacheMisses());
        jdbc.update("UPDATE spk_build_log_metrics SET total=2 WHERE task_id='three'");
        String container = """
        {"id":"%s","projectId":"beta","taskId":null,"role":"builder","state":"running","imageId":"%s"}
        """.formatted("a".repeat(64), ID);
        String sample = inventory("READY", false, last).replace("\"containers\":[]",
            "\"containers\":[" + container + "]");
        service.report(pool, HOST, sample, null);
        Project beta = project("beta");
        assertEquals(0L, beta.cacheHits());
        assertEquals(2L, beta.cacheMisses());
        assertEquals(1, beta.runningContainers());
        assertEquals(List.of(new ContainerDetail("a".repeat(64),
                    ID,
                    "running",
                    "builder",
                    null)),
            beta.containerDetails());
        assertTrue(project("alpha").containerDetails().isEmpty());
        service.report(pool, HOST, sample.replace("READY", "PARTIAL"), null);
        assertNull(project("beta").containerDetails());
        assertEquals(2L, project("beta").cacheMisses());
    }

    @Test
    void aMissingReceiptExpiresWithoutAutomaticallyReissuingTheCommand() {
        String sample = inventory("READY", true, last);
        service.report(pool, HOST, sample, null);
        service.reclaim(request(), "admin");
        Command command = service.report(pool, HOST, sample, null);
        service.report(pool,
            HOST,
            sample,
            "{\"state\":\"SUCCEEDED\",\"imageId\":\"other\",\"id\":\"" +
                command.id() +
                "\"}");
        assertEquals("DISPATCHED", image().state());
        jdbc.update("UPDATE spk_image_reclaims SET updated_at=1 WHERE id=?",
            command.id());
        assertNull(service.report(pool, HOST, sample, null));
        assertEquals("EXPIRED", image().state());
        assertNull(service.report(pool, HOST, "{}", null));
        assertFalse(service.overview().images().stream().anyMatch(Image::eligible));
    }

    @Test
    void protectsUnknownImagesNewTrialsAndPartialSamples() {
        service.report(pool, HOST, inventory("PARTIAL", true, last), null);
        assertFalse(image().eligible());
        service.report(pool, HOST, inventory("READY", false, last), null);
        assertFalse(image().eligible());
        service.report(pool,
            HOST,
            inventory("READY", true, System.currentTimeMillis()),
            null);
        assertFalse(image().eligible());
    }
}

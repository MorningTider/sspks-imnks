package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 在真实认证和 SQLite WAL 事务下并发领取，覆盖控制器读取策略与服务写入租约的边界。
 */
@SpringBootTest(properties = {
        "platform.admin-password=worker-concurrency-test",
        "platform.local-build.enabled=false",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.hikari.maximum-pool-size=4",
        "SPK_WORKER_PASSWORD=",
    })
@AutoConfigureMockMvc
class WorkerHttpConcurrencyTest {

    private static final String ROOT = "/api/worker/builds";
    private static final long GIB = 1L << 30;

    private record Node(String name, String password, String host) {}

    private static final List<Node> NODES = List.of(new Node("worker-one", "1".repeat(64), "a".repeat(64)),
        new Node("worker-two", "2".repeat(64), "a".repeat(64)),
        new Node("worker-three", "3".repeat(64), "b".repeat(64)),
        new Node("worker-four", "4".repeat(64), "b".repeat(64)));

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private BuildTaskService builds;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private PlatformSettingsService policies;

    @Resource
    private ObjectMapper json;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("worker.db"));
        properties.add("platform.storage", () ->
            storage.resolve("packages").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
        properties.add("SPK_WORKER_REGISTRATIONS", () ->
            NODES.stream()
                .map(node -> node.name() + "=" + node.password())
                .collect(Collectors.joining(",")));
    }

    /** 等四个账号都完成密码验证再进入控制器，避免密码计算耗时使请求串行。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class ConcurrentClaims
        implements WebMvcConfigurer, HandlerInterceptor
    {

        private final CyclicBarrier ready = new CyclicBarrier(NODES.size());

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(this).addPathPatterns(ROOT + "/claim");
        }

        @Override
        public boolean preHandle(HttpServletRequest request,
            HttpServletResponse response,
            Object handler) throws Exception {
            ready.await(15, TimeUnit.SECONDS);
            return true;
        }
    }

    @Test
    void simultaneousClaimsRespectHostLimitsAcrossAuthenticatedWorkers() throws Exception {
        ObjectNode settings = json.valueToTree(policies.automation());
        settings
            .put("resourceScheduling", true)
            .put("maxConcurrentBuilds", 3)
            .put("maxBuildsPerHost", 1);
        policies.saveAutomation(json.treeToValue(settings, AutomationSettings.class),
            "test");
        for (Node node : NODES) {
            jdbc.update("""
                INSERT INTO spk_build_tasks
                (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at)
                VALUES (?, 'project', 'example.com', 'TAG', 'v1', ?, 'image', 'QUEUED', ?)
                """,
                UUID.randomUUID().toString(),
                "0".repeat(40),
                Instant.now().toString());
            preflight(node);
        }
        mvc.perform(post(ROOT + "/claim").with(httpBasic(NODES.get(0).name(), NODES.get(1).password()))).andExpect(status().isUnauthorized());

        List<Future<JsonNode>> responses = new ArrayList<>();
        record Attempt(Node owner, String task, String lease) {}
        List<Attempt> attempts = new ArrayList<>();
        Set<String> hosts = new HashSet<>();
        Set<String> tasks = new HashSet<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(NODES.size())) {
            for (Node node : NODES) {
                responses.add(pool.submit(() -> claim(node)));
            }
            for (int i = 0; i < responses.size(); i++) {
                JsonNode claim = responses.get(i).get(25, TimeUnit.SECONDS);
                if (claim.isNull()) continue;
                Node owner = NODES.get(i);
                String task = claim.path("task").required("id").asText();
                String lease = claim.required("leaseId").asText();
                assertTrue(claim.required("executionPermit").asBoolean());
                assertEquals(policies.automation().memoryHeadroomMiB(),
                    claim.required("executionReserveMiB").asInt());
                attempts.add(new Attempt(owner, task, lease));
                assertTrue(hosts.add(owner.host()));
                assertTrue(tasks.add(task));
                assertEquals(owner.host(),
                    jdbc.queryForObject("""
                        SELECT r.host_id FROM spk_build_tasks t JOIN spk_build_reservations r
                            ON r.attempt_id=substr(t.lease_id,-36)
                        WHERE t.state='RUNNING' AND t.id=? AND t.lease_id=?
                        """,
                        String.class,
                        task,
                        owner.name() + "~" + lease));
            }
        }
        assertEquals(2, tasks.size());
        assertEquals(2,
            jdbc.queryForObject("SELECT count(*) FROM spk_build_tasks WHERE state='QUEUED'",
                Integer.class));
        assertEquals(2,
            jdbc.queryForObject("SELECT count(*) FROM spk_build_reservations",
                Integer.class));
        Attempt running = attempts.getFirst();
        Attempt pending = attempts.getLast();
        assertFalse(builds.safeToRecoverTimeout(pending.task()));
        assertEquals(409,
            permit(pending.owner(), running.task(), running.lease()));
        assertEquals(200,
            permit(running.owner(), running.task(), running.lease()));
        assertEquals(409,
            permit(running.owner(), running.task(), running.lease()));
        jdbc.update("UPDATE spk_build_tasks SET lease_until=0 WHERE state='RUNNING'");
        assertFalse(builds.safeToRecoverTimeout(running.task()));
        assertTrue(builds.safeToRecoverTimeout(pending.task()));
        assertEquals(409,
            permit(pending.owner(), pending.task(), pending.lease()));
        jdbc.update("UPDATE spk_build_tasks SET state='TIMED_OUT' WHERE state='RUNNING'");
        assertTrue(builds.safeToRecoverTimeout(pending.task()));
        assertEquals("QUEUED", builds.retry(pending.task()).state());
        assertFalse(builds.safeToRecoverTimeout(pending.task()));
        assertThrows(BuildException.class, () -> builds.retry(pending.task()));
        assertEquals(409,
            permit(pending.owner(), pending.task(), pending.lease()));
        assertEquals(4,
            jdbc.queryForObject("SELECT count(*) FROM spk_build_tasks",
                Integer.class));
    }

    private int permit(Node worker,
        String task,
        String lease) throws Exception {
        return mvc
            .perform(post(ROOT + "/" + task + "/execution-permit")
                    .with(httpBasic(worker.name(), worker.password()))
                    .param("leaseId", lease))
            .andReturn()
            .getResponse()
            .getStatus();
    }

    private void preflight(Node worker) throws Exception {
        ObjectNode resources = json
            .createObjectNode()
            .put("hostId", worker.host())
            .put("os", "macos")
            .put("cpuCores", 8)
            .put("cpuPercent", 15)
            .put("memoryBytes", 16 * GIB)
            .put("availableBytes", 12 * GIB)
            .put("diskBytes", 100 * GIB)
            .put("dockerCores", 8)
            .put("dockerMemoryBytes", 8 * GIB)
            .put("dockerUsedBytes", GIB)
            .put("dockerCpuPercent", 10);
        mvc.perform(post(ROOT + "/preflight")
                .with(httpBasic(worker.name(), worker.password()))
                .param("state", "READY")
                .param("freeBytes", Long.toString(80 * GIB))
                .param("minimumFreeBytes", Long.toString(2 * GIB))
                .param("resources", resources.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"));
    }

    private JsonNode claim(Node worker) throws Exception {
        MvcResult result = mvc
            .perform(post(ROOT + "/claim")
                    .with(httpBasic(worker.name(), worker.password()))
                    .param("heartbeat", "true")
                    .param("executionPermit", "true")
                    .param("httpsGit", "true")
                    .param("executionVersion", "1")
                    .param("buildLimit", "3600")
                    .param("builderLimit", "8")
                    .param("clientLimit", "2")
                    .param("hostArchitecture", "x86_64")
                    .param("targetPlatform", "linux/amd64"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andReturn();
        return json
            .readTree(result.getResponse().getContentAsByteArray())
            .required("data");
    }
}

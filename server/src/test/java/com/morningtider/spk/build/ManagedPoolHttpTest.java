package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 经真实认证和数据库验证主机从零创建、撤销身份、排空与跨主机协调。 */
@SpringBootTest(properties = {
        "platform.admin-password=managed-test",
        "platform.local-build.enabled=false",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example",
        "SPK_WORKER_PASSWORD=",
        "SPK_WORKER_REGISTRATIONS=",
    })
@AutoConfigureMockMvc
class ManagedPoolHttpTest {

    private static final String API = "/api/worker/builds";
    private static final String ADMIN = "/api/admin/builds/worker-pools";
    private static final String HOST = "a".repeat(64);
    private static final String SECRET = "2".repeat(64);

    @TempDir
    static Path home;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private PlatformSettingsService policies;

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + home.resolve("test.db"));
        registry.add("platform.storage", () ->
            home.resolve("packages").toString());
        registry.add("SPK_POOL_MANAGERS",
            () -> "first=" + "1".repeat(64) + ",other=" + "3".repeat(64));
    }

    @BeforeEach
    void clean() throws Exception {
        jdbc.update("DELETE FROM spk_worker_instances");
        jdbc.update("DELETE FROM spk_worker_pool_events");
        jdbc.update("DELETE FROM spk_worker_pools");
        jdbc.update("DELETE FROM spk_build_tasks");
        jdbc.update("DELETE FROM spk_build_image_preparations");
        ObjectNode cfg = json.valueToTree(policies.automation());
        cfg.put("resourceScheduling", true)
            .put("maxConcurrentBuilds", 2)
            .put("maxBuildsPerHost", 2);
        policies.saveAutomation(json.treeToValue(cfg, AutomationSettings.class),
            "test");
    }

    private void enqueue() {
        jdbc.update("INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at) VALUES (?,'test','example.com','TAG','v1',?,'image','QUEUED',?)",
            UUID.randomUUID().toString(),
            "0".repeat(40),
            Instant.now().toString());
    }

    private String resources(String host, int cpu) {
        return json
            .createObjectNode()
            .put("hostId", host)
            .put("os", "macos")
            .put("cpuCores", 8)
            .put("cpuPercent", cpu)
            .put("availableBytes", 8L << 30)
            .put("memoryBytes", 16L << 30)
            .put("dockerCores", 8)
            .put("dockerCpuPercent", 10)
            .put("dockerMemoryBytes", 10L << 30)
            .put("dockerUsedBytes", 0)
            .toString();
    }

    private MockHttpServletRequestBuilder report(String host,
        String processes,
        int cpu) {
        return post(API + "/pool")
            .with(host.equals(HOST)
                    ? httpBasic("first", "1".repeat(64))
                    : httpBasic("other", "3".repeat(64)))
            .param("hostId", host)
            .param("processes", processes)
            .param("resources", resources(host, cpu))
            .param("state", "READY")
            .param("freeBytes", Long.toString(40L << 30))
            .param("minimumFreeBytes", Long.toString(2L << 30))
            .param("hostArchitecture", "x86_64")
            .param("targetPlatform", "linux/amd64")
            .param("pipelineSchemaVersion", "0")
            .param("executionVersion", "1")
            .param("buildSeconds", "3600")
            .param("builderGiB", "8")
            .param("clientGiB", "3")
            .param("offlineImages", "false");
    }

    private JsonNode data(ResultActions result) throws Exception {
        return json
            .readTree(result
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .required("data");
    }

    private JsonNode sync(String processes) throws Exception {
        return data(mvc.perform(report(HOST, processes, 10))).required("enabled");
    }

    private JsonNode overview() throws Exception {
        return data(mvc.perform(get(ADMIN).with(user("admin").roles("ADMIN")))).get(0);
    }

    private JsonNode processTrend(String worker) throws Exception {
        JsonNode nodes = data(mvc.perform(get("/api/admin/builds/workers").with(user("admin").roles("ADMIN"))));
        for (JsonNode node : nodes) {
            if (worker.equals(node.path("name").asText())) return node.required("processTrend");
        }
        return null;
    }

    private ResultActions save(String mode,
        int min,
        int max,
        int revision) throws Exception {
        ObjectNode cfg = json
            .createObjectNode()
            .put("revision", revision)
            .put("mode", mode)
            .put("minimum", min)
            .put("maximum", max)
            .put("fixed", 1)
            .put("idleSeconds", 30)
            .put("scaleUpSeconds", 5)
            .put("cooldownSeconds", 5);
        return save(cfg);
    }

    private ResultActions save(ObjectNode cfg) throws Exception {
        return mvc.perform(put(ADMIN + "/first")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType("application/json")
                .content(json.writeValueAsBytes(cfg)));
    }

    private MockHttpServletRequestBuilder provision(String name) {
        return post(API + "/pool/provision")
            .with(httpBasic("first", "1".repeat(64)))
            .param("hostId", HOST)
            .param("name", name)
            .param("password", SECRET);
    }

    @Test
    void createsFromZeroAndRevokesOnlyAfterConfirmedExit() throws Exception {
        assertTrue(sync("").isEmpty());
        assertEquals(0, overview().path("policy").path("minimum").intValue());
        mvc.perform(post(API + "/claim").with(httpBasic("first", "1".repeat(64)))).andExpect(status().isForbidden());
        mvc.perform(provision("wi-" + "e".repeat(20))).andExpect(status().isConflict());
        enqueue();
        assertTrue(data(mvc.perform(report(HOST, "", 96)))
                .path("enabled")
                .isEmpty());
        String worker = sync("").required(0).asText();
        assertTrue(worker.matches("wi-[0-9a-f]{20}"));
        assertTrue(data(mvc.perform(report("b".repeat(64), "", 5)))
                .path("enabled")
                .isEmpty());
        mvc.perform(provision(worker)).andExpect(status().isOk());
        mvc.perform(post(API + "/pool").with(httpBasic(worker, SECRET))).andExpect(status().isForbidden());
        JsonNode next = sync(worker + ":2323");
        mvc.perform(provision(worker)).andExpect(status().isConflict());
        assertEquals(worker, next.get(0).asText());
        assertFalse(overview().toString().contains(SECRET));
        assertEquals(2323,
            overview().path("members").get(0).path("pid").asInt());
        mvc.perform(post(API + "/preflight")
                .with(httpBasic(worker, SECRET))
                .param("state", "READY")
                .param("processSample",
                    "{\"cpuPercent\":0.0,\"rssBytes\":45678}")
                .param("freeBytes", Long.toString(40L << 30))
                .param("minimumFreeBytes", Long.toString(2L << 30))
                .param("resources", resources(HOST, 5))).andExpect(status().isOk());
        JsonNode lease = data(mvc.perform(post(API + "/claim")
                    .with(httpBasic(worker, SECRET))
                    .param("httpsGit", "true")
                    .param("heartbeat", "true")
                    .param("executionVersion", "1")
                    .param("buildLimit", "3600")
                    .param("builderLimit", "8")
                    .param("clientLimit", "3")));
        assertTrue(lease.hasNonNull("leaseId"));
        assertEquals(45678,
            processTrend(worker).required(0).required("rssBytes").asInt());
        String heartbeat =
            API +
            "/" +
            lease.required("task").required("id").asText() +
            "/heartbeat";
        mvc.perform(post(heartbeat)
                .with(httpBasic(worker, SECRET))
                .param("leaseId", lease.required("leaseId").asText())
                .param("processSample", "{\"cpuPercent\":102.2}")).andExpect(status().isOk());
        JsonNode points = processTrend(worker);
        assertEquals(102.2,
            points
                .required(points.size() - 1)
                .required("cpuPercent")
                .asDouble());
        mvc.perform(post(heartbeat)
                .with(httpBasic(worker, SECRET))
                .param("leaseId", lease.required("leaseId").asText())
                .param("processSample", "{\"cpuPercent\":-1}")).andExpect(status().isOk());
        assertEquals(points, processTrend(worker));
        assertEquals(jdbc
                .queryForObject("SELECT queue_millis FROM spk_build_attempt_claims WHERE task_id IN (SELECT id FROM spk_build_tasks WHERE state='RUNNING')",
                    Long.class)
                .longValue(),
            overview()
                .required("stats")
                .required("averageQueueMillis")
                .longValue());
        // 已有一个繁忙实例。等待窗口未满足前禁止创建，满足后只增加一个。
        enqueue();
        int threshold = policies.automation().cpuPressurePercent();
        jdbc.update("UPDATE spk_worker_pools SET demand_since=1, changed_at=1 WHERE pool='first'");
        JsonNode hot = data(mvc.perform(report(HOST, worker + ":2323", threshold)));
        assertEquals(1, hot.required("enabled").size());
        assertTrue(overview().required("reason").asText().contains("CPU 繁忙"));
        assertEquals(0L,
            jdbc.queryForObject("SELECT demand_since FROM spk_worker_pools WHERE pool='first'",
                Long.class));
        assertEquals(1, sync(worker + ":2323").size());
        jdbc.update("UPDATE spk_worker_pools SET demand_since=1, changed_at=1 WHERE pool='first'");
        assertEquals(2, sync(worker + ":2323").size());
        save("DRAIN", 0, 2, 0).andExpect(status().isOk());
        assertTrue(sync(worker + ":2323").isEmpty());
        assertTrue(overview().path("members").get(0).path("busy").asBoolean());
        assertTrue(sync("").isEmpty());
        assertEquals(1, overview().path("members").size());
        jdbc.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE state='RUNNING'");
        assertTrue(sync("").isEmpty());
        assertTrue(overview().path("members").isEmpty());
        assertNull(processTrend(worker));
        mvc.perform(post(API + "/claim").with(httpBasic(worker, SECRET))).andExpect(status().isUnauthorized());
        save("AUTO", 1, 2, 1).andExpect(status().isOk());
        assertNotEquals(worker, sync("").required(0).asText());
    }

    @Test
    void managedWorkerCanOnlyReserveOnItsAssignedHost() throws Exception {
        enqueue();
        String worker = sync("").required(0).asText();
        mvc.perform(provision(worker)).andExpect(status().isOk());
        sync(worker + ":4242");
        jdbc.update("INSERT INTO spk_build_image_preparations(id,image,state,updated_at) VALUES('pending',?,'QUEUED',1)",
            "registry.example/test@sha256:" + "b".repeat(64));
        mvc.perform(post(API + "/preflight")
                .with(httpBasic(worker, SECRET))
                .param("state", "READY")
                .param("freeBytes", Long.toString(40L << 30))
                .param("minimumFreeBytes", Long.toString(2L << 30))
                .param("resources", resources("b".repeat(64), 5))).andExpect(status().isOk());
        assertTrue(data(mvc.perform(post(API + "/image-preparations/claim").with(httpBasic(worker, SECRET)))).isNull());
        assertTrue(data(mvc.perform(post(API + "/claim")
                        .with(httpBasic(worker, SECRET))
                        .param("httpsGit", "true")
                        .param("heartbeat", "true")
                        .param("executionVersion", "1")
                        .param("buildLimit", "3600")
                        .param("builderLimit", "8")
                        .param("clientLimit", "3"))).isNull());
        assertEquals("QUEUED",
            jdbc.queryForObject("SELECT state FROM spk_build_tasks",
                String.class));
        assertEquals("QUEUED",
            jdbc.queryForObject("SELECT state FROM spk_build_image_preparations",
                String.class));
        mvc.perform(post(API + "/preflight")
                .with(httpBasic(worker, SECRET))
                .param("state", "READY")
                .param("freeBytes", Long.toString(40L << 30))
                .param("minimumFreeBytes", Long.toString(2L << 30))
                .param("resources", resources(HOST, 5))).andExpect(status().isOk());
        assertTrue(data(mvc.perform(post(API + "/image-preparations/claim").with(httpBasic(worker, SECRET)))).hasNonNull("leaseId"));
    }

    @Test
    void resourcePressurePausesPendingStartsWithoutChargingRetryOrIdleTime() throws Exception {
        sync("");
        save("AUTO", 0, 1, 0).andExpect(status().isOk());
        enqueue();
        String worker = sync("").required(0).asText();
        jdbc.update("UPDATE spk_worker_instances SET created_at=1,last_busy=1");
        jdbc.update("UPDATE spk_worker_pools SET changed_at=1");
        assertTrue(data(mvc.perform(report(HOST, "", 99)))
                .required("enabled")
                .isEmpty());
        assertEquals(0,
            overview().required("stats").required("startupFailures").longValue());
        assertEquals(worker, sync("").required(0).asText());
        assertEquals(worker,
            sync(worker + ":123")
                .required(0)
                .asText());
        assertEquals(worker,
            data(mvc.perform(report(HOST, worker + ":123", 99)))
                .required("enabled")
                .required(0)
                .asText());
        assertEquals(1,
            overview().required("stats").required("starts").longValue());
    }

    @Test
    void rejectsDisabledPrewarmWithoutStartingAnExecutorAndAdvancesToNextImage() throws Exception {
        jdbc.update("INSERT INTO spk_build_image_preparations(id,image,state,updated_at) VALUES('bad',?,'QUEUED',1)",
            "disabled.example/test@sha256:" + "d".repeat(64));
        jdbc.update("INSERT INTO spk_build_image_preparations(id,image,state,updated_at) VALUES('next',?,'QUEUED',2)",
            "registry.example/test@sha256:" + "a".repeat(64));
        assertEquals(1, sync("").size());
        assertEquals("REGISTRY_DISABLED",
            jdbc.queryForObject("SELECT failure FROM spk_build_image_preparations WHERE id='bad'",
                String.class));
        assertEquals("image:next",
            jdbc.queryForObject("SELECT intent FROM spk_worker_instances",
                String.class));
        assertEquals("QUEUED",
            jdbc.queryForObject("SELECT state FROM spk_build_image_preparations WHERE id='next'",
                String.class));
    }

    private String startupFailure(String first) {
        ObjectNode failure = json.createObjectNode();
        failure.putArray("failed").add(first);
        return failure
            .put("cleanupPending", 0)
            .put("containersRemoved", 0)
            .put("directoriesRemoved", 0)
            .put("cacheBytesRemoved", 0)
            .put("cacheHits", 0)
            .put("cacheMisses", 0)
            .put("cleanupErrors", 0)
            .toString();
    }

    @Test
    void aBackedOffMemberDoesNotLookIdleToAutomaticScaling() throws Exception {
        enqueue();
        String first = sync("").required(0).asText();
        assertTrue(data(mvc.perform(report(HOST, "", 10).param("metrics", startupFailure(first))))
                .required("enabled")
                .isEmpty());
        jdbc.update("UPDATE spk_worker_pools SET demand_since=1, changed_at=1");
        jdbc.update("UPDATE spk_worker_instance_health SET retry_at=?",
            System.currentTimeMillis() + 60000);
        JsonNode second = sync("");
        assertEquals(1, second.size());
        assertNotEquals(first, second.required(0).asText());
        assertEquals(2, overview().required("members").size());
    }

    @Test
    void backoffAppliesOnlyToFailedMemberAndRetryIsAudited() throws Exception {
        sync("");
        save("AUTO", 2, 2, 0).andExpect(status().isOk());
        String first = sync("").required(0).asText();
        mvc.perform(provision(first)).andExpect(status().isOk());
        String metrics = startupFailure(first);
        JsonNode next = data(mvc.perform(report(HOST, "", 10).param("metrics", metrics))).required("enabled");
        assertEquals(1, next.size());
        String second = next.required(0).asText();
        assertNotEquals(first, second);
        mvc.perform(provision(first)).andExpect(status().isConflict());
        mvc.perform(post(API + "/claim").with(httpBasic(first, SECRET))).andExpect(status().isUnauthorized());
        assertEquals(1,
            overview()
                .required("members")
                .required(0)
                .required("failures")
                .intValue());
        assertTrue(overview()
                .required("members")
                .required(0)
                .required("retryAt")
                .longValue() > 0);
        jdbc.update("UPDATE spk_worker_instance_health SET retry_at=? WHERE name=?",
            System.currentTimeMillis() - 1,
            first);
        assertEquals(2, sync(second + ":302").size());
        mvc.perform(provision(first)).andExpect(status().isOk());
        assertEquals(2, sync(first + ":123," + second + ":302").size());
        JsonNode stats = overview().required("stats");
        assertEquals(1, stats.required("startupFailures").intValue());
        assertEquals(2, stats.required("starts").intValue());
        assertEquals(1, stats.required("recoveries").intValue());
    }

    @Test
    void replacesTimedOutIdentityAndPreservesExtendedPolicyOnLegacySave() throws Exception {
        JsonNode initial = data(mvc.perform(report(HOST, "", 10)));
        assertEquals(4096, initial.required("cacheLimitMiB").intValue());
        ObjectNode policy = (ObjectNode) overview().required("policy");
        assertEquals(30, policy.required("scaleUpCooldownSeconds").intValue());
        assertEquals(15, policy.required("scaleUpSeconds").intValue());
        assertEquals(180, policy.required("cooldownSeconds").intValue());
        save(policy.put("cacheRetentionDays", 366)).andExpect(status().isBadRequest());
        save(policy
                .put("cacheRetentionDays", 15)
                .put("cacheLimitMiB", 512)
                .put("startupRetries", 0)
                .put("startupTimeoutSeconds", 11)
                .put("minimum", 1)).andExpect(status().isOk());
        save("AUTO", 1, 2, 1).andExpect(status().isOk());
        JsonNode result = data(mvc.perform(report(HOST, "", 10)));
        assertEquals(15, result.required("cacheRetentionDays").intValue());
        assertEquals(512, result.required("cacheLimitMiB").intValue());
        String original = result.required("enabled").required(0).asText();
        jdbc.update("UPDATE spk_worker_instances SET created_at=1");
        assertTrue(sync("").isEmpty());
        JsonNode view = overview();
        assertEquals(1,
            view.required("stats").required("destroyed").intValue());
        assertEquals(1,
            view.required("stats").required("startupFailures").intValue());
        String replacement = view.required("enabled").required(0).asText();
        assertNotEquals(original, replacement);
        assertTrue(view.required("events").toString().contains("自动替换"));
        mvc.perform(provision(original)).andExpect(status().isConflict());
        jdbc.update("UPDATE spk_worker_instance_health SET retry_at=?",
            System.currentTimeMillis() - 1);
        assertEquals(replacement, sync("").required(0).asText());
        sync(replacement + ":112");
        assertEquals(1,
            overview().required("stats").required("recoveries").intValue());
    }

    @Test
    void resumeCanUseAFreeSlotWithoutCancellingDrainingProcesses() throws Exception {
        sync("");
        save("AUTO", 2, 2, 0).andExpect(status().isOk());
        String first = sync("").required(0).asText();
        String second = sync(first + ":11")
            .required(1)
            .asText();
        sync(first + ":11," + second + ":22");
        save("DRAIN", 0, 2, 1).andExpect(status().isOk());
        save("AUTO", 1, 2, 2).andExpect(status().isOk());
        assertTrue(sync(first + ":11," + second + ":22").isEmpty());
        jdbc.update("UPDATE spk_worker_instance_health SET retiring_at=1 WHERE name=?",
            first);
        jdbc.update("UPDATE spk_worker_instances SET last_busy=1 WHERE name=?",
            first);
        String third = sync(first + ":11")
            .required(0)
            .asText();
        assertNotEquals(first, third);
        assertNotEquals(second, third);
        assertEquals(2, overview().required("members").size());
        sync(first + ":11," + third + ":33");
        assertEquals(1,
            jdbc.queryForObject("SELECT count(*) FROM spk_worker_pool_events WHERE action='排空超时'",
                Integer.class));
        assertEquals(third,
            sync(third + ":33")
                .required(0)
                .asText());
    }

    @Test
    void validatesAndPersistsReclamationReportWithoutDuplicatingEvents() throws Exception {
        ObjectNode metrics = json.createObjectNode();
        metrics.putArray("failed");
        metrics
            .put("cleanupPending", 2)
            .put("cleanupErrors", 1)
            .put("cacheHits", 8)
            .put("cacheMisses", 2)
            .put("containersRemoved", 3)
            .put("directoriesRemoved", 5)
            .put("cacheBytesRemoved", 4096L);
        for (int index = 0; index < 2; index++) {
            mvc.perform(report(HOST, "", 10).param("metrics", metrics.toString())).andExpect(status().isOk());
        }
        JsonNode view = overview();
        assertEquals(2,
            view.required("stats").required("cleanupPending").intValue());
        assertEquals(4096,
            view.required("stats").required("cacheBytesRemoved").intValue());
        assertEquals(8,
            view.required("stats").required("cacheHits").intValue());
        assertEquals(2, view.required("events").size());
        assertEquals(1, view.required("trend").size());
        assertEquals(40L << 30,
            view.required("trend").required(0).required("freeBytes").longValue());
        assertEquals(10,
            view.required("trend").required(0).required("cpuPercent").intValue());
        mvc.perform(report(HOST, "", 10).param("metrics",
                metrics.put("cleanupPending", -1).toString())).andExpect(status().isBadRequest());
        mvc.perform(report(HOST, "", 10).param("metrics", "{\"failed\":[\"x\"]}")).andExpect(status().isBadRequest());
        assertEquals(2,
            overview().required("stats").required("cleanupPending").intValue());
    }

    @Test
    void loweringResidentFloorDrainsIdleProcessAndSamplesConfirmedExitImmediately() throws Exception {
        sync("");
        save("AUTO", 2, 4, 0).andExpect(status().isOk());
        String first = sync("").required(0).asText();
        String second = sync(first + ":100")
            .required(1)
            .asText();
        String both = first + ":100," + second + ":200";
        sync(both);
        jdbc.update("UPDATE spk_worker_instances SET last_busy=last_busy-1 WHERE name=?",
            first);
        save("AUTO", 1, 2, 1).andExpect(status().isOk());
        JsonNode pending = overview();
        assertEquals(2, pending.required("members").size());
        assertEquals(1, pending.required("enabled").size());
        assertTrue(pending.required("reason").asText().contains("手动下调常驻"));
        assertEquals(second, sync(both).required(0).asText());
        JsonNode before = overview().required("trend");
        assertEquals(2,
            before
                .required(before.size() - 1)
                .required("running")
                .asInt());

        assertEquals(1, sync(second + ":200").size());
        JsonNode done = overview();
        assertEquals(1, done.required("members").size());
        assertEquals(1,
            done.required("stats").required("destroyed").intValue());
        JsonNode after = done.required("trend");
        assertEquals(1,
            after
                .required(after.size() - 1)
                .required("running")
                .asInt());
        sync(second + ":200");
        assertEquals(after, overview().required("trend"));
        save("AUTO", 0, 2, 2).andExpect(status().isOk());
        assertTrue(sync(second + ":200").isEmpty());
        sync("");
        assertTrue(overview().required("members").isEmpty());
    }

    @Test
    void simultaneousLimitReductionDoesNotDoubleCountOrDrainBurstCapacity() throws Exception {
        sync("");
        save("AUTO", 3, 4, 0).andExpect(status().isOk());
        String first = sync("").required(0).asText();
        String second = sync(first + ":100")
            .required(1)
            .asText();
        String third = sync(first + ":100," + second + ":200")
            .required(2)
            .asText();
        sync(first + ":100," + second + ":200," + third + ":300");
        // 已有一个弹性名额。下调上限和常驻各一，不能重复排空。
        jdbc.update("UPDATE spk_worker_pools SET minimum=2");
        save("AUTO", 1, 2, 1).andExpect(status().isOk());
        assertEquals(2, overview().required("enabled").size());
        save("AUTO", 1, 2, 2).andExpect(status().isOk());
        assertEquals(2, overview().required("enabled").size());
    }

    @Test
    void reducingFloorKeepsCapacityForQueuedAndLeasedWork() throws Exception {
        sync("");
        save("AUTO", 1, 2, 0).andExpect(status().isOk());
        String worker = sync("").required(0).asText();
        String process = worker + ":100";
        sync(process);
        enqueue();
        save("AUTO", 0, 2, 1).andExpect(status().isOk());
        assertEquals(worker, sync(process).required(0).asText());
        save("AUTO", 1, 2, 2).andExpect(status().isOk());
        jdbc.update("UPDATE spk_build_tasks SET state='RUNNING',lease_id=?,lease_until=?",
            worker + "~" + UUID.randomUUID(),
            System.currentTimeMillis() + 60000);
        save("AUTO", 0, 2, 3).andExpect(status().isOk());
        assertEquals(worker, sync(process).required(0).asText());
        JsonNode trend = overview().required("trend");
        assertEquals(1,
            trend
                .required(trend.size() - 1)
                .required("busy")
                .asInt());
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_worker_pool_events WHERE action='排空'",
                Integer.class));
    }

    @Test
    void idleWindowResidentFloorAndVersionChecks() throws Exception {
        sync("");
        save("AUTO", 2, 1, 0).andExpect(status().isBadRequest());
        save("AUTO", 2, 2, 0).andExpect(status().isOk());
        save("AUTO", 0, 2, 0).andExpect(status().isConflict());
        String first = sync("").required(0).asText();
        String second = sync(first + ":100")
            .required(1)
            .asText();
        String both = first + ":100," + second + ":200";
        // 第二个实例尚未确认启动，不能把唯一已就绪的实例排空。
        save("AUTO", 1, 2, 1).andExpect(status().isOk());
        assertEquals(2, sync(both).size());
        jdbc.update("UPDATE spk_worker_instances SET last_busy=1 WHERE name=?",
            first);
        assertEquals(2, sync(both).size());
        jdbc.update("UPDATE spk_worker_pools SET changed_at=1");
        assertEquals(second, sync(both).required(0).asText());
        assertEquals(1, sync(second + ":200").size());
        jdbc.update("UPDATE spk_worker_instances SET last_busy=1");
        assertEquals(1, sync(second + ":200").size());
        save("AUTO", 0, 2, 2).andExpect(status().isOk());
        assertTrue(sync(second + ":200").isEmpty());
        assertTrue(sync("").isEmpty());
        assertTrue(overview().path("members").isEmpty());
        mvc.perform(report(HOST, "forged:100", 3)).andExpect(status().isBadRequest());
    }
}

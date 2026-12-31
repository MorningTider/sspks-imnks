package com.morningtider.spk.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.platform.dto.DeliveryHealth;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 使用独立数据库和制品目录验证管理台权限、启动采样及响应字段。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=local-monitor-test",
    })
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class PlatformMonitorApiTest {

    private static final String URL = "/api/admin/platform/monitor";

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry props) {
        props.add("platform.storage", () ->
            root.resolve("private-volume").toString());
    }

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Test
    void onlyAdminsCanReadServerResources() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).with(user("member").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.samples").doesNotExist());
    }

    @Test
    void startupSampleIsAvailableBeforeFirstPollAndRefreshIsReadOnly() throws Exception {
        JsonNode samples = readSamples();
        assertEquals(1, samples.size());
        assertEquals(samples, readSamples());
        JsonNode sample = samples.get(0);
        Set<String> fields = new HashSet<>();
        sample.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("sampledAt",
                "cpuPercent",
                "cpuCores",
                "memoryUsedBytes",
                "memoryTotalBytes",
                "diskAvailableBytes",
                "diskTotalBytes",
                "processCpuPercent",
                "heapUsedBytes",
                "heapMaxBytes",
                "threadCount",
                "uptimeSeconds",
                "memory"),
            fields);
        assertFalse(Instant.parse(sample.get("sampledAt").asText()).isAfter(Instant.now()));
        assertTrue(sample.get("cpuCores").asInt() > 0);
        JsonNode memory = sample.path("memory");
        if (memory.path("availableBytes").isNumber()) {
            long available = memory.get("availableBytes").asLong();
            assertTrue(available >= 0 &&
                    available <= sample.get("memoryTotalBytes").asLong());
        }
        assertTrue(sample.get("diskAvailableBytes").isNumber());
        assertTrue(sample.get("diskTotalBytes").asLong() > 0);
        assertTrue(sample.get("heapUsedBytes").asLong() > 0);
        assertTrue(sample.get("threadCount").asInt() > 0);
        assertTrue(sample.get("uptimeSeconds").isNumber());
    }

    private JsonNode readSamples() throws Exception {
        String response = mvc
            .perform(get(URL).with(user("owner").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("0"))
            .andExpect(jsonPath("$.data.intervalSeconds").value(60))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(response.contains("private-volume"));
        return mapper.readTree(response).path("data").path("samples");
    }

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private DeliveryHealthMapper delivery;

    @Resource
    private UpstreamWorkflowScheduleCheckMapper checks;

    @Test
    void deliverySeparatesRetryRoundsAndProtectsChangedCandidates() throws Exception {
        String path = URL + "/delivery";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("member").roles("USER"))).andExpect(status().isForbidden());
        long now = System.currentTimeMillis();
        for (String id : List.of("svc-a", "svc-b")) {
            jdbc.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES(?,?,'','BRANCH','main','')",
                id,
                id);
        }
        jdbc.update("INSERT INTO upstream_workflow_schedule_checks(id,project_id,entry_id,scheduled_at,checked_at,outcome) VALUES('a','svc-a','',?,?, 'FAILED'),('b','svc-a','',?,?,'SKIPPED'),('c','svc-b','',?,?,'FAILED')",
            now - 200,
            now - 200,
            now,
            now,
            now,
            now);
        jdbc.update("INSERT INTO upstream_workflow_schedule_retries VALUES('b','a')");
        checks.track("b", "r4", 1);
        jdbc.update("INSERT INTO upstream_observations VALUES('svc-b','','BRANCH','main','222','2026-01-01T12:00:00Z')");
        delivery.hold(new DeliveryHealth.Hold("svc-b",
                "svc-b",
                "r1",
                "BRANCH_REWRITTEN",
                "main",
                "111",
                "main",
                "222",
                now));
        assertTrue(delivery.held("svc-b"));
        assertFalse(delivery.held("svc-a"));
        mvc.perform(get(path).with(user("owner").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.snapshot.projects[0].unresolved").value(1))
            .andExpect(jsonPath("$.data.snapshot.projects[1].checks").value(1))
            .andExpect(jsonPath("$.data.snapshot.projects[1].retried").value(1))
            .andExpect(jsonPath("$.data.snapshot.projects[1].unresolved").value(0))
            .andExpect(jsonPath("$.data.snapshot.holds[0].currentSha").value("222"))
            .andExpect(jsonPath("$.data.snapshot.incidents.length()").value(2))
            .andExpect(jsonPath("$.data.snapshot.projects[1].recovered").value(1))
            .andExpect(jsonPath("$.data.snapshot.projects[1].automaticChecks").value(1))
            .andExpect(jsonPath("$.data.snapshot.projects[1].automaticRecovered").value(1))
            .andExpect(jsonPath("$.data.snapshot.alerts.length()").value(1));
        assertEquals(1,
            checks.begin("next", "svc-b", "", null, now + 1, now + 1));
        checks.track("next", "r5", 1);
        assertTrue(checks.interrupted(now).isEmpty());
        var expired = checks.interrupted(now + 2).getFirst();
        assertEquals("r5", expired.revision());
        assertEquals(2, expired.attempt());
        assertEquals(1, checks.finish("next", "FAILED", null, null, null));
        assertEquals(0, checks.finish("next", "STARTED", null, null, null));
        assertTrue(checks.interrupted(now + 2).isEmpty());
        assertEquals(2,
            delivery
                .alerts(now - 1000, now - 600000)
                .getFirst()
                .occurrences());
        assertEquals(0, delivery.resolve("svc-b", "r0"));
        String review = path + "/svc-b/review/r1";
        mvc.perform(post(review).with(user("member").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        assertTrue(delivery.held("svc-b"));
        mvc.perform(post(review).with(user("owner").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        assertFalse(delivery.held("svc-b"));
        assertEquals(0, delivery.resolve("svc-b", "r1"));
    }
}

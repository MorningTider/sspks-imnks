package com.morningtider.spk.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
}

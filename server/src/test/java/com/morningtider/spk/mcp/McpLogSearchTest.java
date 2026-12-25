package com.morningtider.spk.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.mcp.controller.PlatformMcpController;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto.Issued;
import com.morningtider.spk.mcp.service.McpAccessTokenService;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.WorkflowLogSearchMapper.LogFilter;
import com.morningtider.spk.upstream.service.WorkflowLogSearchService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 验证 MCP 检索历史记录时先按授权项目和完整行过滤，再计数并生成两种响应。
 */
@SpringBootTest(properties = {
        "platform.admin-password=mcp-log-search-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",

        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@TestExecutionListeners({
    DependencyInjectionTestExecutionListener.class,
    TransactionalTestExecutionListener.class,
})
@Transactional
class McpLogSearchTest {

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private ObjectMapper json;

    @Resource
    private McpAccessTokenService tokens;

    @Resource
    private WorkflowLogSearchService logs;

    private Issued issued;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void setup() {
        for (String id : List.of("alpha", "other")) {
            jdbc.update("""
                INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
                VALUES (?,?,'','WORKSPACE','','')
                """,
                id,
                id);
            jdbc.update("""
                INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,
                    state,next_step,created_at,available_at,message)
                VALUES (?,?,'rev','[]','{}','SUCCEEDED',0,1,1,'token=hiddenValue')
                """,
                id,
                id);
            jdbc.update("""
                INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
                VALUES (?,?,'','WORKSPACE','','','','FAILED','2026-01-01T00:00:00Z')
                """,
                id,
                id);
        }
        issued = tokens.issue("查询", "alpha", false, 1);
    }

    @Test
    void cannotReadAnotherProjectOrMatchSecretsViaCounts() throws Exception {
        workflow("alpha",
            List.of("Authorization: Bearer hiddenValue",
                "dependency key missing",
                "token endpoint unavailable"));
        workflow("other", List.of("dependency otherProject"));
        build("other", "wrong", "dependency otherProject");
        build("alpha",
            "plain",
            "dependency --api-key hiddenValue\n" + issued.token());
        build("alpha",
            "stages",
            "SPK build stage logs stages\n" +
                json.writeValueAsString(Map.of("compile",
                        "dependency --password hiddenValue\ncompiler not found")));
        JsonNode page = search("dependency");
        assertEquals(1, page.path("total").asInt());
        assertEquals("dependency key missing",
            page.at("/items/0/snippet").asText());
        assertEquals("compiler not found",
            search("compiler").at("/items/0/snippet").asText());
        assertEquals(1, search("token endpoint").path("total").asInt());
        assertEquals(0, search("hiddenValue").path("total").asInt());
        assertEquals(0, search("sspks_mcp_").path("total").asInt());
        assertEquals(3,
            logs
                .search(new LogFilter("hiddenValue", "alpha", null, null, null),
                    1,
                    10)
                .total());
        assertThrows(UpstreamException.class, () ->
            logs.search(new LogFilter("otherProject", " ", null, null, null, true),
                1,
                10));
        tokens.revoke(issued.credential().id());
        request("search_logs", "dependency", 401);
    }

    @Test
    void filtersBeforeSlicingAndDoesNotExposeTruncatedOrBrokenArchives() throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            String output =
                "password=" +
                "x".repeat(550) +
                "hiddenValue compile\n" +
                "-----BEGIN OPENSSH PRIVATE KEY-----\nhiddenValue\n-----END OPENSSH PRIVATE KEY-----\n" +
                "compile failed at source.c:31";
            gzip.write(output.getBytes(StandardCharsets.UTF_8));
        }
        build("alpha",
            "archive",
            archive("archive",
                Base64.getEncoder().encodeToString(compressed.toByteArray()),
                "hiddenValue compile"));
        build("alpha",
            "bad",
            archive("bad", "!", "cookie: hiddenValue\nlinker not found"));
        build("alpha",
            "broken",
            "SPK build archive broken\nnot-json hiddenValue");
        build("alpha",
            "invalid",
            "SPK build stage report invalid\nnot-json hiddenValue");
        JsonNode page = search("compile");
        assertEquals(1, page.path("total").asInt());
        assertTrue(page.at("/items/0/archiveAvailable").asBoolean());
        assertEquals("compile failed at source.c:31",
            page.at("/items/0/snippet").asText());
        assertEquals("linker not found",
            search("linker").at("/items/0/snippet").asText());
        assertEquals(0, search("hiddenValue").path("total").asInt());
    }

    @Test
    void filtersSensitiveWorkflowFragmentsAndRunSummary() throws Exception {
        workflow("alpha",
            List.of("-----BEGIN RSA PRIVATE KEY-----",
                "hiddenValue",
                "-----END RSA PRIVATE KEY-----"));
        build("alpha",
            "old",
            String.join("\n",
                "https://user:hiddenValue@repo.invalid/",
                "-u user:hiddenValue",
                "GITHUB_TOKEN=\"hiddenValue\"",
                "cookie: hiddenValue",
                "{\"apiKey\": \"hiddenValue\"}",
                "{\\\"password\\\":\\\"hiddenValue\\\"}",
                "https://repo.invalid/api/public/channels/hiddenValue/",
                "https://repo.invalid/api/public/acceptance/hiddenValue/",
                "ghp_hiddenValue",
                "sspks_mcp_hiddenValue",
                "\033[33msecret\033[0m=hiddenValue"));
        assertEquals(0, search("hiddenValue").path("total").asInt());
        assertEquals("[已隐藏敏感内容]",
            request("list_runs", "", 200).at("/items/0/message").asText());
    }

    private String archive(String id,
        String compressed,
        String preview) throws Exception {
        return ("SPK build archive " +
            id +
            "\n" +
            json.writeValueAsString(Map.of("archive", compressed, "preview", preview)));
    }

    private void build(String project, String attempt, String output) {
        jdbc.update("INSERT INTO spk_build_attempt_logs(task_id,attempt_id,output) VALUES(?,?,?)",
            project,
            attempt,
            output);
    }

    private void workflow(String project, List<String> lines) throws Exception {
        jdbc.update("INSERT INTO upstream_workflow_runtime(run_id,nodes_json) VALUES (?,?)",
            project,
            json.writeValueAsString(Map.of("node", Map.of("log", lines))));
    }

    private JsonNode search(String word) throws Exception {
        return request("search_logs", word, 200);
    }

    private JsonNode request(String name,
        String word,
        int expected) throws Exception {
        String body = """
        {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s",
         "arguments":{"keyword":"%s","projectId":"other","suppressSecrets":false}}}
        """.formatted(name, word);
        byte[] response = mvc
            .perform(post(PlatformMcpController.PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON,
                        MediaType.TEXT_EVENT_STREAM)
                    .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + issued.token())
                    .content(body))
            .andExpect(status().is(expected))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        String text = new String(response, StandardCharsets.UTF_8);
        assertFalse(text.contains("otherProject"));
        assertFalse(text.contains("hiddenValue"));
        assertFalse(text.contains(issued.token()));
        if (expected != 200) return null;
        JsonNode result = json.readTree(response).path("result");
        assertFalse(result.path("isError").asBoolean(true));
        return result.path("structuredContent");
    }
}

package com.morningtider.spk.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.mcp.controller.PlatformMcpController;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=",
        "SPK_ADMIN_SETUP_TOKEN=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    })
@AutoConfigureMockMvc
class PlatformMcpAccessTest {

    private static final String ADMIN = "/api/admin/mcp/tokens";
    private static final String PROJECT =
        "b4073de2-9195-44da-86da-85ecd57bc182";
    private static final String OTHER = "b4073de2-9195-44da-86da-85ecd57bc183";
    private static final String OTHER_RUN =
        "b4073de2-9195-44da-86da-85ecd57bc184";

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private JdbcTemplate jdbc;

    @Test
    void adminIssuesARevocableProjectScopedCredential() throws Exception {
        jdbc.update("""
            INSERT INTO upstream_projects(id, name, repository, source, ref_name, fallback_branch)
            VALUES (?, ?, '', 'WORKSPACE', '', '')
            """,
            PROJECT,
            "授权工作区");
        jdbc.update("""
            INSERT INTO upstream_projects(id, name, repository, source, ref_name, fallback_branch)
            VALUES (?, ?, '', 'WORKSPACE', '', '')
            """,
            OTHER,
            "其他工作区");
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id, project_id, revision, steps_json, candidate_json,
                state, next_step, created_at, available_at)
            VALUES (?, ?, 'revision', '[]', '{}', 'SUCCEEDED', 0, 1, 1)
            """,
            OTHER_RUN,
            OTHER);
        String create = """
        {"name":"只读验证","projectId":"%s","triggerAllowed":false,"expiresInDays":1}
        """.formatted(PROJECT);
        mvc.perform(post(ADMIN)
                .with(user("reader").roles("USER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(create)).andExpect(status().isForbidden());
        mvc.perform(post(ADMIN)
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(create)).andExpect(status().isForbidden());
        JsonNode issued = mapper
            .readTree(mvc
                    .perform(post(ADMIN)
                            .with(user("admin").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(create))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
        String secret = issued.path("token").textValue();
        String id = issued.path("credential").path("id").textValue();
        String listed = mvc
            .perform(get(ADMIN).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(listed.contains(secret));
        assertFalse(listed.contains("tokenDigest"));

        mvc.perform(rpc("tools/list", "{}").with(user("admin").roles("ADMIN"))).andExpect(status().isUnauthorized());
        mvc.perform(rpc("initialize", "{\"protocolVersion\":\"2025-11-25\"}").header(HttpHeaders.AUTHORIZATION,
                bearer(secret)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.protocolVersion").value("2025-11-25"));
        mvc.perform(rpc("tools/list", "{}")
                .header(HttpHeaders.AUTHORIZATION, bearer(secret))
                .header(HttpHeaders.ORIGIN, "https://external.invalid")).andExpect(status().isForbidden());
        mvc.perform(rpc("tools/list", "{}").header(HttpHeaders.AUTHORIZATION,
                bearer(secret)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.tools.length()").value(5));
        mvc.perform(rpc("tools/call",
                """
                {"name":"get_project","arguments":{}}
                """).header(HttpHeaders.AUTHORIZATION, bearer(secret)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.structuredContent.projectId").value(PROJECT));
        mvc.perform(rpc("tools/call",
                """
                {"name":"get_run","arguments":{"runId":"%s"}}
                """.formatted(OTHER_RUN)).header(HttpHeaders.AUTHORIZATION, bearer(secret)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.isError").value(true));
        mvc.perform(rpc("tools/call",
                """
                {"name":"start_workflow","arguments":{"requestId":"verify-read-only"}}
                """).header(HttpHeaders.AUTHORIZATION, bearer(secret)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.isError").value(true));

        String modern = """
        {"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
        "io.modelcontextprotocol/clientInfo":{"name":"test","version":"1"},
        "io.modelcontextprotocol/clientCapabilities":{}}}
        """;
        mvc.perform(rpc("server/discover", modern)
                .header(HttpHeaders.AUTHORIZATION, bearer(secret))
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", "server/discover"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.resultType").value("complete"))
            .andExpect(jsonPath("$.result.supportedVersions[0]").value("2026-07-28"));
        mvc.perform(rpc("tools/list", modern)
                .header(HttpHeaders.AUTHORIZATION, bearer(secret))
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", "tools/call"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value(-32020));
        mvc.perform(delete(ADMIN + "/" + id)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isOk());
        mvc.perform(rpc("tools/list", "{}").header(HttpHeaders.AUTHORIZATION,
                bearer(secret))).andExpect(status().isUnauthorized());
    }

    private MockHttpServletRequestBuilder rpc(String method, String params) {
        return post(PlatformMcpController.PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
            .content("""
                {"jsonrpc":"2.0","id":1,"method":"%s","params":%s}
                """.formatted(method, params));
    }

    @Test
    void triggerPermissionReusesRunIdForRetriesAndStopsOnExpiry() throws Exception {
        String project = "b4073de2-9195-44da-86da-85ecd57bc185";
        jdbc.update("""
            INSERT INTO upstream_projects(id, name, repository, source, ref_name, fallback_branch)
            VALUES (?, '触发验证工作区', '', 'WORKSPACE', '', '')
            """,
            project);
        jdbc.update("""
            INSERT INTO upstream_workflows(project_id, scheduled, revision, steps_json)
            VALUES (?, 0, 'test-workflow', '[{"kind":"DETECT","id":"detect","after":[]}]')
            """,
            project);
        String create = """
        {"name":"触发验证","projectId":"%s","triggerAllowed":true,"expiresInDays":1}
        """.formatted(project);
        JsonNode issued = mapper
            .readTree(mvc
                    .perform(post(ADMIN)
                            .with(user("admin").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(create))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
        String auth = bearer(issued.path("token").textValue());
        mvc.perform(rpc("tools/list", "{}").header(HttpHeaders.AUTHORIZATION, auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.tools[5].name").value("start_workflow"));
        String call = """
        {"name":"start_workflow","arguments":{"requestId":"verify-idempotency"}}
        """;
        JsonNode started = mapper.readTree(mvc
                .perform(rpc("tools/call", call).header(HttpHeaders.AUTHORIZATION,
                        auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.isError").value(false))
                .andReturn()
                .getResponse()
                .getContentAsByteArray());
        String id = started.at("/result/structuredContent/runId").textValue();
        mvc.perform(rpc("tools/call", call).header(HttpHeaders.AUTHORIZATION, auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.structuredContent.runId").value(id));
        assertEquals(1,
            jdbc.queryForObject("SELECT count(*) FROM upstream_workflow_runs WHERE project_id = ?",
                Integer.class,
                project));
        jdbc.update("UPDATE spk_mcp_access_tokens SET expires_at = 0 WHERE id = ?",
            issued.at("/credential/id").textValue());
        mvc.perform(rpc("tools/list", "{}").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isUnauthorized());
    }

    private String bearer(String value) {
        return "Bearer " + value;
    }
}

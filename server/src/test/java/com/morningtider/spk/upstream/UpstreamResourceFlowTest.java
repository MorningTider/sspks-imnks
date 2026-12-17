package com.morningtider.spk.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=resource-fixture-password",
        "platform.upstream.workflow-runner.enabled=false",
    })
@AutoConfigureMockMvc
class UpstreamResourceFlowTest {

    private static final String BASE = "/api/admin/upstream/resources";
    private static final String PROJECT =
        "70b69e62-477d-4bb5-9695-3d4e7e494992";
    private static final String WORKFLOW =
        "/api/admin/upstream/projects/" + PROJECT + "/workflow";

    @TempDir
    static Path storage;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private UpstreamWorkflowService workflow;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () -> storage.toString());
    }

    @Test
    void storesTheAuthoritativeResourceRevisionInWorkflowAndRun() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes);
            TarArchiveOutputStream archive = new TarArchiveOutputStream(gzip)) {
            TarArchiveEntry entry = new TarArchiveEntry("payload");
            entry.setSize(1);
            archive.putArchiveEntry(entry);
            archive.write(1);
            archive.closeArchiveEntry();
        }
        byte[] content = bytes.toByteArray();
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        Files.write(storage.resolve(sha + ".tar.gz"), content);
        jdbc.update("""
            INSERT INTO upstream_projects(id, name, repository, source, ref_name, fallback_branch)
            VALUES (?, 'Resource fixture', '', 'WORKSPACE', '', '')
            """,
            PROJECT);
        String setup = """
        {"name":"Pinned resource","type":"STORED_ARCHIVE","location":{"sha256":"%s"}}
        """.formatted(sha);
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        JsonNode resource = response(admin(post(BASE), setup));
        String id = resource.path("id").textValue();
        String revisionId = resource.path("revisionId").textValue();
        mvc.perform(get(BASE)
                .with(user("admin").roles("ADMIN"))
                .param("keyword", "PINNED")
                .param("type", "STORED_ARCHIVE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].id").value(id));
        String draft = """
        {"scheduled":false,"steps":[{"id":"source","kind":"RESOURCE","value":"STORED_ARCHIVE","after":[],
        "settings":{"resource":{"id":"%s","revisionId":"%s","name":"untrusted"}},
        "values":{"inputs":[{"name":"sha256","type":"STRING","literal":"untrusted"}],"outputs":[]}}]}
        """.formatted(id, revisionId);
        mvc.perform(admin(put(WORKFLOW), draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.name").value("Pinned resource"))
            .andExpect(jsonPath("$.data.steps[0].values.inputs[0].literal").value(sha));
        JsonNode other = response(admin(post("/api/admin/upstream/projects"),
                """
                {"name":"Sharing project","source":"WORKSPACE","repository":"","refName":"","fallbackBranch":""}
                """));
        String shared =
            "/api/admin/upstream/projects/" +
            other.path("id").asText() +
            "/workflow";
        mvc.perform(admin(put(shared), draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.revisionId").value(revisionId));
        String change = """
        {"previousRevisionId":"%s","name":"Renamed resource","type":"STORED_ARCHIVE",
        "location":{"sha256":"%s"}}
        """.formatted(revisionId, sha);
        JsonNode changed = response(admin(put(BASE + "/" + id), change));
        mvc.perform(admin(put(BASE + "/" + id), change)).andExpect(status().isConflict());
        mvc.perform(admin(post(BASE + "/" + id + "/archive").param("revision",
                    changed.path("revisionId").asText()),
                "")).andExpect(status().isOk());
        mvc.perform(get(BASE).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(admin(put(WORKFLOW),
                draft.replace("\"id\":\"source\"", "\"id\":\"another\""))).andExpect(status().isConflict());
        mvc.perform(admin(put(WORKFLOW), draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.revisionId").value(revisionId));
        mvc.perform(get(shared).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.revisionId").value(revisionId));
        String runId = response(admin(post(WORKFLOW + "/runs"), ""))
            .path("id")
            .asText();
        workflow.executeNext();
        mvc.perform(get(WORKFLOW + "/runs/" + runId).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[0].settings.resource.revisionId").value(revisionId))
            .andExpect(jsonPath("$.data.nodes[0].outputs.archive.sha256").value(sha));
    }

    @Test
    void attachesIndependentWorkflowsWithoutChangingTheDefaultProject() throws Exception {
        String api = "/api/admin/upstream/projects";
        String draft = """
        {"name":"Software","source":"WORKSPACE","repository":"","refName":"","fallbackBranch":""}
        """;
        String parent = response(admin(post(api), draft))
            .path("id")
            .asText();
        ObjectNode child = (ObjectNode) mapper.readTree(draft);
        child.put("name", "Import").put("parentId", parent);
        JsonNode saved = response(admin(post(api), child.toString()));
        assertEquals(parent, saved.path("parentId").asText());
        assertEquals("Software", saved.path("parentName").asText());
        child.put("name", "Publish");
        assertEquals(parent,
            response(admin(post(api), child.toString()))
                .path("parentId")
                .asText());
        child.put("parentId", saved.path("id").asText());
        mvc.perform(admin(post(api), child.toString())).andExpect(status().isBadRequest());
        mvc.perform(admin(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(api + "/" + parent),
                "")).andExpect(status().isConflict());
    }

    @Test
    void defaultsApprovalToTheCreatorAcrossEditsAndHonorsAnExplicitReviewer() throws Exception {
        String project = "eb60ab67-4103-4011-8884-052a6a7f6920";
        String path = "/api/admin/upstream/projects/" + project + "/workflow";
        String inbox = "/api/account/workflow-approvals";
        jdbc.update("""
            INSERT INTO upstream_projects(id, name, repository, source, ref_name, fallback_branch)
            VALUES (?, 'Approval fixture', '', 'WORKSPACE', '', '')
            """,
            project);
        jdbc.update("INSERT INTO spk_admin_accounts (username, password_hash) VALUES ('reviewer', 'test')");
        String draft = """
        {"scheduled":false,"steps":[{"id":"default-review","kind":"APPROVAL","name":"Default review",
        "value":"WORKFLOW","after":[],"settings":{"approval":{"mode":"MANUAL"}}},
        {"id":"explicit-review","kind":"APPROVAL","name":"Explicit review","value":"WORKFLOW",
        "after":["default-review"],"settings":{"approval":{"mode":"MANUAL","approver":"reviewer"}}}]}
        """;
        mvc.perform(admin(put(path), draft)).andExpect(status().isOk());
        mvc.perform(admin(put(path),
                draft.replace("Default review", "Updated review")).with(user("editor").roles("ADMIN"))).andExpect(status().isOk());
        String runId = response(admin(post(path + "/runs"), "").with(user("editor").roles("ADMIN")))
            .path("id")
            .asText();
        workflow.executeNext();
        String item = inbox + "/" + project + "/" + runId + "/default-review";
        mvc.perform(get(inbox).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].nodeId").value("default-review"));
        mvc.perform(get(inbox).with(user("editor").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(item).with(user("editor").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(admin(post(item), "{\"approved\":true}")).andExpect(status().isOk());
        workflow.executeNext();
        mvc.perform(get(inbox).with(user("reviewer").roles("USER")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].nodeId").value("explicit-review"));
        mvc.perform(get(inbox).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(admin(post(inbox + "/" + project + "/" + runId + "/explicit-review"),
                "{\"approved\":false,\"note\":\"fixture denied\"}").with(user("reviewer").roles("USER"))).andExpect(status().isOk());
        workflow.executeNext();
        assertEquals("审批拒绝",
            workflow.readRun(project, runId).outcome().label());
        assertEquals("fixture denied",
            workflow.readRun(project, runId).outcome().reason());
    }

    private JsonNode response(MockHttpServletRequestBuilder request) throws Exception {
        return mapper
            .readTree(mvc
                    .perform(request)
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request,
        String body) {
        return request
            .with(user("admin").roles("ADMIN"))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    }
}

package com.morningtider.spk.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.portable.component.PortableBindings;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.Preview;
import com.morningtider.spk.portable.dto.TransferDto.Publication;
import com.morningtider.spk.portable.dto.TransferDto.Request;
import com.morningtider.spk.portable.dto.TransferDto.Slot;
import com.morningtider.spk.portable.dto.TransferDto.Template;
import com.morningtider.spk.portable.exception.PortableException;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.transaction.TransactionalTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 本地 SQLite 上的声明交换、权限、模板并发与草稿隔离。 */
@SpringBootTest(properties = {
        "platform.admin-password=portable-test",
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
class WorkflowTransferTest {

    private static final String PATH = "/api/admin/workflow-library";
    private static final String HASH = "sha256:" + "a".repeat(64);

    @TempDir
    static Path storage;

    @Resource
    private WorkflowTransferService transfer;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private PortableBindings references;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private JdbcTemplate jdbc;

    private String source;
    private String target;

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
    void setup() throws Exception {
        source = create("Source");
        target = create("Target");
        workflow.save(source, definition("compile"), "admin");
    }

    private String create(String name) throws Exception {
        return json
            .readTree(mvc
                    .perform(post("/api/admin/upstream/projects")
                            .with(user("admin").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of("name",
                                        name,
                                        "source",
                                        "WORKSPACE",
                                        "repository",
                                        ""))))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .at("/data/id")
            .asText();
    }

    private UpstreamWorkflowDto definition(String title) throws Exception {
        return json.readValue("""
            {"steps":[
              {"id":"compile","name":"%s","kind":"SCRIPT","after":[],"script":{
                "image":"%s","workDirectory":".","command":"echo source-only-script"}},
              {"id":"review","kind":"GATE","after":["compile"],"value":"source-only-parameter"}]}
            """.formatted(title, HASH),
            UpstreamWorkflowDto.class);
    }

    private Request request(Document doc, String template, String revision) {
        Map<String, String> values = new HashMap<>();
        for (Slot slot : doc.slots())
            values.put(slot.key(),
                switch (slot.kind()) {
                    case "SCRIPT" -> "echo rebound";
                    case "IMAGE" -> "sha256:" + "b".repeat(64);
                    default -> "确认继续";
                });
        return new Request(target,
            doc.format(),
            doc.content(),
            values,
            template,
            revision);
    }

    private JsonNode postAdmin(String route, Object body) throws Exception {
        return json
            .readTree(mvc
                    .perform(post(PATH + route)
                            .with(user("admin").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(body)))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    @Test
    void roundTripRequiresExplicitBindingsAndNeverReplacesLiveRevision() throws Exception {
        Document doc = transfer.export(source, "JSON");
        Document yaml = transfer.export(source, "YAML");
        assertEquals(doc.digest(), yaml.digest());
        assertFalse(yaml.content().contains("source-only"));
        assertFalse(doc.content().contains(HASH));
        assertFalse(doc.content().contains(source));
        assertEquals(doc.digest(),
            transfer.inspect(yaml.content(), "YAML").digest());
        assertEquals(doc.digest(),
            postAdmin("/inspect",
                Map.of("content", yaml.content(), "format", "YAML"))
                .path("digest")
                .asText());
        assertThrows(PortableException.class, () ->
            transfer.export(target, "JSON"));
        Request empty = new Request(target,
            "JSON",
            doc.content(),
            Map.of(),
            null,
            "");
        Preview missing = transfer.preview(empty);
        assertFalse(missing.valid());
        assertEquals(3, missing.missing().size());
        assertThrows(PortableException.class, () ->
            transfer.save(empty, "admin"));
        Request request = request(yaml, null, "");
        JsonNode check = postAdmin("/preview", request);
        assertTrue(check.path("valid").asBoolean(), check.toString());
        assertFalse(check.path("changes").isEmpty());
        JsonNode persisted = postAdmin("/drafts", request);
        String id = persisted.path("id").asText();
        assertEquals(doc.digest(), persisted.path("digest").asText());
        assertEquals(id, transfer.drafts(target).getFirst().id());
        UpstreamWorkflowDto draft = transfer.draft(id);
        assertNull(draft.revision());
        assertFalse(draft.scheduled());
        assertTrue(draft.entries().isEmpty());
        assertEquals("echo rebound",
            draft.steps().getFirst().script().command());
        assertEquals(List.of("compile"), draft.steps().getLast().after());
        assertNull(workflow.configuration(target).revision());
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM upstream_workflow_runs",
                Integer.class));
        workflow.save(target, draft, "admin");
        assertThrows(PortableException.class, () ->
            transfer.save(request, "admin"));
        assertThrows(PortableException.class, () -> transfer.draft(id));
    }

    @Test
    void templateVersionsAreImmutableAndRequireOptimisticPreview() throws Exception {
        Document first = transfer.export(source, "JSON");
        Publication request = new Publication(source,
            "Compiler",
            "开发编译",
            0,
            first.digest());
        JsonNode v1 = postAdmin("/templates", request);
        assertEquals(1, v1.path("version").asInt());
        assertThrows(PortableException.class, () ->
            transfer.publish(request, "admin"));
        String initial = workflow
            .save(target, definition("独立版本"), "admin")
            .revision();
        Request importRequest = request(first, v1.path("id").asText(), initial);
        Draft draft = transfer.save(importRequest, "admin");
        assertEquals(initial, transfer.draft(draft.id()).revision());
        workflow.save(source, definition("编译扩展"), "admin");
        Document second = transfer.export(source, "JSON");
        assertThrows(PortableException.class, () ->
            transfer.publish(new Publication(source, "Compiler", "v2", 1, first.digest()),
                "admin"));
        Template v2 = transfer.publish(new Publication(source, "Compiler", "v2", 1, second.digest()),
            "admin");
        assertEquals(2, v2.version());
        assertEquals(2, transfer.templates("cOmPi").size());
        assertEquals(1, transfer.templates("开发").size());
        assertEquals(first.digest(),
            transfer.template(draft.templateId(), "YAML").digest());
        assertEquals(initial, workflow.configuration(target).revision());
        assertThrows(PortableException.class, () ->
            transfer.preview(request(second, draft.templateId(), initial)));
    }

    @Test
    void rejectsHiddenValuesMalformedFormatsAndUnsafeYaml() throws Exception {
        String content = transfer.export(source, "JSON").content();
        ObjectNode doc = (ObjectNode) json.readTree(content);
        ((ObjectNode) doc.at("/steps/0/script")).put("command",
            "source-secret");
        assertThrows(PortableException.class, () ->
            transfer.inspect(doc.toString(), "JSON"));
        for (String text : List.of("!evil {}",
            "name: &item hello\\ncopy: *item",
            "a: 1\\na: 2",
            "---\\n{}\\n---\\n{}",
            "!!java.net.URL {}")) {
            assertThrows(PortableException.class, () ->
                transfer.inspect(text.replace("\\n", "\n"), "YAML"));
        }
        assertThrows(PortableException.class, () ->
            transfer.inspect(content + content, "JSON"));
        assertThrows(PortableException.class, () ->
            transfer.inspect(content.replaceFirst("\\{",
                    "{\\\"schema\\\":\\\"duplicate\\\","),
                "JSON"));
        assertThrows(PortableException.class, () ->
            transfer.inspect(content, "XML"));
        assertThrows(PortableException.class, () ->
            transfer.inspect("a".repeat(262145), "JSON"));
        assertThrows(PortableException.class, () ->
            transfer.inspect(content.replace("\"compile\"", "\"ghp_123456789abcdef\""),
                "JSON"));
        Request invalid = request(transfer.export(source, "JSON"), null, "");
        invalid.bindings().put("/steps/0/script/image", "latest");
        assertFalse(transfer.preview(invalid).valid());
        invalid.bindings().put("/steps/0/settings/approval", "AUTO");
        assertFalse(transfer.preview(invalid).valid());
    }

    @Test
    void administrativeEndpointsRejectNonAdmins() throws Exception {
        mvc.perform(get(PATH + "/templates")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/drafts")
                .param("projectId", source)
                .with(user("regular").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(post(PATH + "/templates")
                .with(user("regular").roles("USER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
    }

    private JsonNode resource(String name, String digest) throws Exception {
        return json
            .readTree(mvc
                    .perform(post("/api/admin/upstream/resources")
                            .with(user("admin").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of("name",
                                        name,
                                        "type",
                                        "ARCHIVE",
                                        "location",
                                        Map.of("url",
                                            "https://example.test/" + name,
                                            "sha256",
                                            digest)))))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    @Test
    void rebindsPinnedArchiveByTargetRevisionWithoutCopyingOriginUrl() throws Exception {
        JsonNode left = resource("original", "1".repeat(64));
        JsonNode right = resource("replacement", "2".repeat(64));
        UpstreamWorkflowDto initial = json.readValue("""
            {"steps":[{"id":"archive","kind":"RESOURCE","value":"ARCHIVE","after":[],
             "settings":{"resource":{"id":"%s","revisionId":"%s"}}}]}
            """.formatted(left.path("id").asText(),
                left.path("revisionId").asText()),
            UpstreamWorkflowDto.class);
        workflow.save(source, initial, "admin");
        Document doc = transfer.export(source, "YAML");
        assertFalse(doc.content().contains("example.test"));
        assertFalse(doc.content().contains(left.path("revisionId").asText()));
        assertEquals(1, doc.slots().size());
        Slot slot = doc.slots().getFirst();
        assertEquals("RESOURCE", slot.kind());
        Request request = new Request(target,
            "YAML",
            doc.content(),
            Map.of(slot.key(), right.path("revisionId").asText()),
            null,
            "");
        Preview preview = transfer.preview(request);
        assertTrue(preview.valid(), preview.toString());
        Draft draft = transfer.save(request, "admin");
        UpstreamWorkflowDto stored = transfer.draft(draft.id());
        assertEquals(right.path("id").asText(),
            stored.steps().getFirst().settings().resource().id());
        assertEquals("https://example.test/replacement",
            stored
                .steps()
                .getFirst()
                .values()
                .inputs()
                .getFirst()
                .literal()
                .asText());
        assertNull(workflow.configuration(target).revision());
        mvc.perform(delete("/api/admin/upstream/resources/{id}",
                right.path("id").asText())
                .param("revision", right.path("revisionId").asText())
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void nestedMatrixAndChildProjectsDoNotCarrySourceRevisions() throws Exception {
        UpstreamProjectDto project = json.readValue("{\"source\":\"WORKSPACE\"}",
            UpstreamProjectDto.class);
        UpstreamWorkflowDto flow = json.readValue("""
            {"steps":[{"id":"matrix","kind":"FOR_EACH","value":"SPK_MATRIX","after":[],
            "call":{"revision":"source-pin","argument":["x86_64","arm64"],"steps":[
               {"id":"app","kind":"BUILD_APPLICATION","after":[],"value":"source-default",
                "settings":{"variants":[{"architecture":"x86_64","revision":"source-x86"},{"architecture":"arm64","revision":"source-arm"}]}}
            ]}},{"id":"child","kind":"CALL","after":["matrix"],"call":{"projectId":"source-project","revision":"source-child",
            "steps":[{"id":"script","kind":"GATE","after":[],"value":"source-argument"}]}}]}
            """,
            UpstreamWorkflowDto.class);
        PortableBindings.Plan plan = references.extract(project, flow);
        assertFalse(plan.tree().toString().contains("source-"));
        assertEquals(4, plan.slots().size());
        assertEquals(2,
            plan
                .slots()
                .stream()
                .filter(slot -> "RECIPE".equals(slot.kind()))
                .count());
        Document doc = transfer.inspect(plan.tree().toString(), "JSON");
        assertEquals(doc.digest(),
            transfer.inspect(doc.content(), "JSON").digest());
    }

    @Test
    void stripsCredentialIdsPinnedResourcesDeviceAndApprovalState() throws Exception {
        UpstreamProjectDto project = json.readValue("""
            {"source":"RELEASE","credentialId":"private-clone","githubCredentialId":"private-github","repository":"https://example.test/private-repo"}
            """,
            UpstreamProjectDto.class);
        UpstreamWorkflowDto flow = json.readValue("""
            {"revision":"private-latest","scheduled":true,"steps":[
            {"id":"upstream","kind":"RESOURCE","after":[],"value":"UPLOAD","settings":{"resource":{"id":"private-id","revisionId":"private-pin"}},"values":{"inputs":[{"name":"artifactId","type":"STRING","literal":"private-id"}]}},
            {"id":"build","kind":"BUILD_APPLICATION","after":["upstream"],"value":"private-build","settings":{"fallbackRevision":"private-fallback"}},
            {"id":"device","kind":"DEVICE_ACCEPTANCE","after":["build"],"value":"private-policy"},
            {"id":"approve","kind":"APPROVAL","after":["device"],"settings":{"approval":{"mode":"AUTO","approver":"private-reviewer"}}}]}
            """,
            UpstreamWorkflowDto.class);
        PortableBindings.Plan plan = references.extract(project, flow);
        String content = plan.tree().toString();
        assertFalse(content.contains("private-"));
        assertFalse(content.contains("AUTO"));
        assertFalse(content.contains("scheduled"));
        assertEquals(6, transfer.inspect(content, "JSON").slots().size());
        assertEquals(2,
            plan
                .slots()
                .stream()
                .filter(slot -> "RECIPE".equals(slot.kind()))
                .count());
    }
}

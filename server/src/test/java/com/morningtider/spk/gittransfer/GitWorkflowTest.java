package com.morningtider.spk.gittransfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Bind;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Comparison;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Confirmation;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Destination;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Source;
import com.morningtider.spk.gittransfer.dto.GitWorkflowDto.Sync;
import com.morningtider.spk.gittransfer.service.GitWorkflowService;
import com.morningtider.spk.portable.component.WorkflowDifference;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.dto.GitCredentialDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import com.morningtider.spk.upstream.service.impl.WorkflowGitTransport;
import com.morningtider.spk.upstream.service.impl.WorkflowGitTransport.Head;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 使用隔离数据库验证来源权限、导出与草稿关联、越权和竞态。
 * Git 协议本身由独立 HTTPS 用例覆盖，迁移编解码器在本测试中仅提供确定的文档。
 */
@SpringBootTest(properties = {
        "platform.admin-password=git-workflow-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@AutoConfigureMockMvc
class GitWorkflowTest {

    private static final String ROOT = "/api/admin/workflow-git/";
    private static final String URL = "https://git.example/test/repository";
    private static final String SHA = "a".repeat(40);
    private static final String PATH = ".sspks/workflow.yaml";
    private static final String DIGEST = "b".repeat(64);
    private static final String RAW = "# private comment\nsteps: []";
    private static final Document INCOMING = new Document("YAML",
        "steps: []",
        DIGEST,
        "WORKSPACE",
        List.of());
    private static final Document CURRENT = new Document("JSON",
        "{\"steps\":[]}",
        DIGEST,
        "WORKSPACE",
        List.of());

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private GitWorkflowService service;

    @Resource
    private GitCredentialService credentials;

    @Resource
    private ObjectMapper json;

    @Resource
    private MockMvc mvc;

    @MockitoBean
    private WorkflowTransferService transfer;

    @MockitoBean
    private HttpsGitVersionLookup git;

    @MockitoBean
    private WorkflowGitTransport transport;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("git.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_GIT_CREDENTIAL_MASTER_KEY", () -> "a".repeat(64));
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @Test
    void comparisonUsesProjectCredentialsAndReturnsOnlyCheckedContentAndChangedPaths() throws Exception {
        project("source", URL);
        project("target", "");
        workflow("target");
        credential("source", "https://git.example");
        when(git.workflowFile(eq(URL),
                eq(SHA),
                eq(PATH),
                any(GitRepositoryAccessDto.class),
                eq(256 * 1024))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            GitRepositoryAccessDto login = call.getArgument(3);
            assertEquals("fixture", login.username());
            assertEquals("test-only", login.secret());
            return RAW.getBytes(StandardCharsets.UTF_8);
        });
        portable();
        String previous = "{\"steps\":[\"unsafe-value\"]}";
        when(transfer.export("target", "JSON")).thenReturn(new Document("JSON",
                previous,
                "c".repeat(64),
                "WORKSPACE",
                List.of()));
        when(transfer.normalized(previous, "JSON")).thenReturn(json.readTree(previous));
        String result = mvc
            .perform(request("target/compare", source("source")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.projectId").value("target"))
            .andExpect(jsonPath("$.data.sourceProjectId").value("source"))
            .andExpect(jsonPath("$.data.content").value(INCOMING.content()))
            .andExpect(jsonPath("$.data.projectRevision").value("r1"))
            .andExpect(jsonPath("$.data.changeCount").value(1))
            .andExpect(jsonPath("$.data.changes[0].path").value("/steps/0"))
            .andExpect(jsonPath("$.data.changes[0].kind").value("REMOVED"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(result.contains("test-only"));
        assertFalse(result.contains("private comment"));
        assertFalse(result.contains("unsafe-value"));
        assertTrue(service.links("target").isEmpty());
        assertEquals("r1",
            db.queryForObject("SELECT revision FROM upstream_workflows WHERE project_id='target'",
                String.class));
    }

    @Test
    void savedRevisionRequiresSameExportedDocumentAndLinkIsIdempotent() throws Exception {
        project("existing", URL);
        workflow("existing");
        anonymousFile();
        portable();
        when(transfer.export("existing", "JSON")).thenReturn(CURRENT);
        ObjectNode body = source("existing")
            .put("digest", DIGEST)
            .put("expectedRevision", "r1");
        mvc.perform(request("existing/link", body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.actor").value("admin"))
            .andExpect(jsonPath("$.data.projectRevision").value("r1"));
        mvc.perform(request("existing/link", body)).andExpect(status().isOk());
        mvc.perform(get(ROOT + "existing/links").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].commit").value(SHA))
            .andExpect(jsonPath("$.data[0].repository").doesNotExist());
        mvc.perform(request("existing/link",
                body.deepCopy().put("expectedRevision", "stale"))).andExpect(status().isConflict());
        mvc.perform(request("existing/link",
                body.deepCopy().put("digest", "9".repeat(64)))).andExpect(status().isConflict());
        mvc.perform(request("existing/link", body.deepCopy().put("draftId", "overlap"))).andExpect(status().isConflict());
        when(transfer.export("existing", "JSON")).thenReturn(new Document("JSON", "{}", "c".repeat(64), "WORKSPACE", List.of()));
        mvc.perform(request("existing/link", body)).andExpect(status().isConflict());
        db.update("DELETE FROM upstream_projects WHERE id='existing'");
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM spk_workflow_git_links WHERE project_id='existing'",
                Integer.class));
    }

    @Test
    void onlyAdministratorsWithCsrfCanReadAndSourceCannotBeOverriddenByRequest() throws Exception {
        String url = ROOT + "target/compare";
        String body = source("source").toString();
        mvc.perform(post(url)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isUnauthorized());
        mvc.perform(post(url)
                .with(user("reader").roles("USER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(post(url)
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(get(ROOT + "target/links").with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(request("target/compare",
                source("source").put("repository",
                    "https://other.example/user/repo"))).andExpect(status().isBadRequest());
        mvc.perform(request("target/link", source("source").put("credentialId", "test"))).andExpect(status().isBadRequest());
        verifyNoInteractions(git, transfer);
    }

    @Test
    void invalidRefsPathsUnconfiguredWorkspacesAndCredentialMismatchesCannotRead() {
        project("workspace", "");
        project("restricted", URL);
        credential("restricted", "https://other.example");
        for (String path : List.of("notes.txt",
            "x.json/../ok.yaml",
            "/absolute.json",
            ".git/secret.json",
            "sub/.GIT/example.yaml",
            "nested//bad.yml",
            "*.yaml",
            "x.yaml\n",
            "a".repeat(240) + ".json")) {
            assertThrows(UpstreamException.class, () ->
                service.compare("restricted", new Source(null, SHA, path)));
        }
        for (String ref : List.of("main",
            "HEAD",
            "abc123",
            "0".repeat(40),
            "a".repeat(39),
            "B".repeat(40))) {
            assertThrows(UpstreamException.class, () ->
                service.compare("restricted", new Source(null, ref, PATH)));
        }
        Source valid = new Source(null, SHA, PATH);
        assertEquals(UpstreamErrorCode.WORKFLOW_GIT_SOURCE.getCode(),
            assertThrows(UpstreamException.class, () ->
                service.compare("workspace", valid)).getErrorCode());
        assertEquals(UpstreamErrorCode.GIT_CREDENTIAL_ORIGIN_MISMATCH.getCode(),
            assertThrows(UpstreamException.class, () ->
                service.compare("restricted", valid)).getErrorCode());
        verify(git, never()).workflowFile(anyString(),
            anyString(),
            anyString(),
            any(),
            anyInt());
        verifyNoInteractions(transfer);
    }

    @Test
    void draftRequiresBothMatchingProjectAndCanonicalSourceDigest() throws Exception {
        project("draft-source", URL);
        project("draft-target", "");
        project("draft-other", "");
        portable();
        anonymousFile();
        db.update("""
            INSERT INTO spk_portable_drafts(id,project_id,digest,creator,created_at,workflow_json,context_digest)
            VALUES('draft','draft-target',?,'test',1,'{}',?)
            """,
            DIGEST,
            "c".repeat(64));
        ObjectNode body = source("draft-source")
            .put("digest", DIGEST)
            .put("draftId", "draft");
        mvc.perform(request("draft-other/link", body)).andExpect(status().isConflict());
        db.update("UPDATE spk_portable_drafts SET digest=? WHERE id='draft'",
            "a".repeat(64));
        mvc.perform(request("draft-target/link", body)).andExpect(status().isConflict());
        db.update("UPDATE spk_portable_drafts SET digest=? WHERE id='draft'",
            DIGEST);
        mvc.perform(request("draft-target/link", body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.draftId").value("draft"))
            .andExpect(jsonPath("$.data.projectRevision").doesNotExist());
        assertEquals(1, service.links("draft-target").size());
        assertTrue(service.links("draft-other").isEmpty());
    }

    @Test
    void submissionRejectsRepositoryChangedDuringReadAndCannotBindArbitraryDraft() throws Exception {
        project("edited", URL);
        project("blank", "");
        Source source = new Source("edited", SHA, PATH);
        portable();
        anonymousFile();
        Comparison result = service.compare("blank", source);
        assertEquals(1, result.changeCount());
        assertEquals("ADDED", result.changes().getFirst().kind());
        Bind draft = new Bind(source, DIGEST, "no-such-draft", null);
        assertEquals(UpstreamErrorCode.WORKFLOW_GIT_MISMATCH.getCode(),
            assertThrows(UpstreamException.class, () ->
                service.link("blank", draft, "admin")).getErrorCode());
        when(git.workflowFile(eq(URL), eq(SHA), eq(PATH), isNull(), anyInt())).thenAnswer(call -> {
            db.update("UPDATE upstream_projects SET repository='https://git.example/other/repo' WHERE id='edited'");
            return RAW.getBytes(StandardCharsets.UTF_8);
        });
        assertEquals(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED.getCode(),
            assertThrows(UpstreamException.class, () ->
                service.link("blank", draft, "admin")).getErrorCode());
        assertTrue(service.links("blank").isEmpty());
    }

    @Test
    void rejectsInvalidUtf8OversizeAndSourceErrorsBeforeDocumentParsing() {
        project("malformed", URL);
        Source source = new Source(null, SHA, PATH);
        when(git.workflowFile(eq(URL), eq(SHA), eq(PATH), isNull(), anyInt()))
            .thenReturn(new byte[] { (byte) 0xc0 }, new byte[256 * 1024 + 1])
            .thenThrow(new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_FILE));
        for (int i = 0; i < 3; i++) {
            assertEquals(UpstreamErrorCode.WORKFLOW_GIT_FILE.getCode(),
                assertThrows(UpstreamException.class, () ->
                    service.compare("malformed", source)).getErrorCode());
        }
        verifyNoInteractions(transfer);
    }

    @Test
    void deltaCountsBeyondPreviewLimitAndEscapesJsonPointerKeys() {
        ObjectNode current = json.createObjectNode();
        ObjectNode next = json.createObjectNode();
        current.put("a~/b", 1);
        next.put("a~/b", 2);
        for (int i = 0; i < 100; i++) next.put("x" + i, i);
        WorkflowDifference.Summary summary = WorkflowDifference.summarize(current,
            next);
        assertEquals(101, summary.count());
        assertEquals(100, summary.changes().size());
        assertEquals("/a~0~1b", summary.changes().getFirst().path());
        assertEquals("CHANGED", summary.changes().getFirst().kind());
    }

    @Test
    void administratorMustConfirmSameProjectSingleRevisionAndCannotSupplyBodyOrForce() throws Exception {
        project("writer", URL);
        workflow("writer");
        credential("writer", "https://git.example");
        portable();
        when(transfer.export("writer", "YAML")).thenReturn(INCOMING);
        when(transport.head(eq(URL), eq("main"), eq(PATH), any())).thenReturn(new Head(SHA, null));
        String pushed = "d".repeat(40);
        when(transport.push(eq(URL),
                eq("main"),
                eq(PATH),
                any(),
                eq(SHA),
                any(),
                any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(INCOMING.content(),
                new String((byte[]) call.getArgument(5), StandardCharsets.UTF_8));
            call.<Runnable>getArgument(6).run();
            return pushed;
        });
        ObjectNode target = json
            .createObjectNode()
            .put("branch", "main")
            .put("path", PATH);
        String result = mvc
            .perform(request("writer/preview", target))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("CREATE"))
            .andExpect(jsonPath("$.data.ticket").isString())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertFalse(result.contains("test-only"));
        ObjectNode push = target
            .deepCopy()
            .put("parent", SHA)
            .put("expectedRevision", "r1")
            .put("digest", DIGEST)
            .put("ticket", json.readTree(result).at("/data/ticket").asText())
            .put("confirmWrite", true);
        mvc.perform(request("writer/push", push.deepCopy().put("force", true))).andExpect(status().isBadRequest());
        mvc.perform(request("writer/push", push.deepCopy().put("content", "other"))).andExpect(status().isBadRequest());
        mvc.perform(request("writer/push", push.deepCopy().put("confirmWrite", false))).andExpect(status().isConflict());
        mvc.perform(request("writer/push", push.deepCopy().put("branch", "release"))).andExpect(status().isConflict());
        mvc.perform(request("writer/push",
                push.deepCopy().put("parent", "f".repeat(40)))).andExpect(status().isConflict());
        mvc.perform(request("other/push", push)).andExpect(status().isConflict());
        mvc.perform(request("writer/push", push).with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(request("writer/push", push).with(user("other-user").roles("ADMIN"))).andExpect(status().isConflict());
        mvc.perform(request("writer/push", push))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.commit").value(pushed));
        mvc.perform(request("writer/push", push)).andExpect(status().isConflict());
        assertEquals(1, service.links("writer").size());
        verify(transport).push(eq(URL),
            eq("main"),
            eq(PATH),
            any(),
            eq(SHA),
            any(),
            any());
    }

    @Test
    void comparesLastRevisionAndRejectsDivergenceRemovalAndConcurrentEdit() throws Exception {
        project("sync", URL);
        workflow("sync");
        portable();
        Destination target = new Destination("main", PATH);
        when(transfer.export("sync", "YAML")).thenReturn(INCOMING);
        when(transport.head(eq(URL), eq("main"), eq(PATH), any())).thenReturn(new Head(SHA, null));
        assertEquals(null, service.preview("sync", target, "admin").ticket());
        credential("sync", "https://git.example");
        when(transport.head(eq(URL), eq("main"), eq(PATH), any())).thenReturn(new Head(SHA, RAW.getBytes(StandardCharsets.UTF_8)));
        assertEquals("EQUAL", service.preview("sync", target, "admin").state());
        String next = "d".repeat(64);
        Document changed = new Document("YAML",
            "steps: [1]",
            next,
            "WORKSPACE",
            List.of());
        when(transfer.export("sync", "YAML")).thenReturn(changed);
        assertEquals("UNLINKED",
            service.preview("sync", target, "admin").state());
        db.update("""
            INSERT INTO spk_workflow_git_links(project_id,source_project_id,repository,commit_sha,file_path,digest,target_kind,target_id,actor,linked_at)
            VALUES('sync','sync',?,?,?,?, 'REVISION','r0','admin',1)
            """,
            URL,
            SHA,
            PATH,
            DIGEST);
        Sync allowed = service.preview("sync", target, "admin");
        assertEquals("PUSH", allowed.state());
        db.update("UPDATE upstream_workflows SET revision='r2' WHERE project_id='sync'");
        assertThrows(UpstreamException.class, () ->
            service.push("sync",
                new Confirmation(target,
                    SHA,
                    "r1",
                    next,
                    allowed.ticket(),
                    true),
                "admin"));
        when(transfer.inspect(RAW, "YAML")).thenReturn(new Document("YAML",
                "steps: [2]",
                "c".repeat(64),
                "WORKSPACE",
                List.of()));
        Sync conflict = service.preview("sync", target, "admin");
        assertEquals("CONFLICT", conflict.state());
        assertEquals(null, conflict.ticket());
        when(transfer.export("sync", "YAML")).thenReturn(INCOMING);
        assertEquals("PULL", service.preview("sync", target, "admin").state());
        when(transport.head(eq(URL), eq("main"), eq(PATH), any())).thenReturn(new Head(SHA, null));
        assertEquals("REMOVED",
            service.preview("sync", target, "admin").state());
        verify(transport, never()).push(any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any());
    }

    private void project(String id, String repository) {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES(?,?,?,?,'','')
            """,
            id,
            id,
            repository,
            repository.isEmpty() ? "WORKSPACE" : "RELEASE");
    }

    private void workflow(String project) {
        db.update("INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json) VALUES(?,0,'r1','[]')",
            project);
    }

    private void credential(String id, String origin) {
        GitCredentialDto credential = credentials.save(null,
            new GitCredentialDto(null, "test-" + id, origin, "fixture", true),
            "test-only");
        db.update("INSERT INTO upstream_project_credentials(project_id,credential_id) VALUES(?,?)",
            id,
            credential.id());
    }

    private void portable() throws Exception {
        when(transfer.inspect(RAW, "YAML")).thenReturn(INCOMING);
        when(transfer.normalized(INCOMING.content(), "YAML")).thenReturn(json.readTree(CURRENT.content()));
    }

    private void anonymousFile() {
        when(git.workflowFile(eq(URL), eq(SHA), eq(PATH), isNull(), anyInt())).thenReturn(RAW.getBytes(StandardCharsets.UTF_8));
    }

    private ObjectNode source(String project) {
        return json
            .createObjectNode()
            .put("sourceProjectId", project)
            .put("commit", SHA)
            .put("path", PATH);
    }

    private MockHttpServletRequestBuilder request(String route,
        ObjectNode body) {
        return post(ROOT + route)
            .with(user("admin").roles("ADMIN"))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body.toString());
    }
}

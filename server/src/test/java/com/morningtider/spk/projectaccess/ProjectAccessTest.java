package com.morningtider.spk.projectaccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 使用临时 SQLite、真实安全过滤器和真实工作流声明，远端 SSH 用本地模拟替代。
 */
@SpringBootTest(properties = {
        "platform.admin-password=temporary-scope-password",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEVICE_MASTER_KEY=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    })
@AutoConfigureMockMvc
class ProjectAccessTest {

    private static final String ADMIN = "/api/admin/member-access";
    private static final String SCOPE = "/api/account/project-space";
    private static final String DEVICE = "/api/account/device-space";
    private static final String DRAFTS = SCOPE + "/alpha/drafts";
    private static final String FINGERPRINT = "SHA256:" + "S".repeat(43);

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry config) {
        config.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + temp.resolve("scope.db"));
        config.add("platform.storage", () -> temp.resolve("spks").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            temp.resolve("deps").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            temp.resolve("images").toString());
    }

    @Resource
    private JdbcTemplate db;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private MockMvc mvc;

    @Resource
    private DeviceService devices;

    @Resource
    private DeviceAgentService agents;

    @Resource
    private WorkflowTransferService transfer;

    @Resource
    private UpstreamWorkflowService workflows;

    @MockitoBean
    private DeviceSshClient ssh;

    @BeforeEach
    void initialize() {
        db.update("DELETE FROM upstream_projects");
        db.update("DELETE FROM spk_devices");
        for (String id : List.of("dev", "review", "observer", "other")) {
            db.update("INSERT OR IGNORE INTO spk_admin_accounts SELECT ?,password_hash FROM spk_admin_accounts WHERE username='admin'",
                id);
            db.update("INSERT OR IGNORE INTO spk_account_roles VALUES(?,'USER')",
                id);
        }
        for (String id : List.of("alpha", "beta")) {
            db.update("""
                INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
                VALUES(?,?,'https://never-show.invalid/repository','WORKSPACE','','')
                """,
                id,
                id);
            db.update("""
                INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
                VALUES(?,0,'r1','[{"id":"first","name":"确认","value":"","kind":"GATE","after":[]}]')
                """,
                id);
        }
    }

    private JsonNode call(String actor,
        MockHttpServletRequestBuilder action,
        Object body,
        int expected) throws Exception {
        if (actor != null) action.with(user(actor).roles("admin".equals(actor) ? "ADMIN" : "USER"));
        if (body != null) action
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(body));
        MockHttpServletResponse response = mvc
            .perform(action)
            .andReturn()
            .getResponse();
        assertEquals(expected,
            response.getStatus(),
            () -> response.getStatus() + " " + response.getErrorMessage());
        if (expected != 200) return null;
        JsonNode result = mapper.readTree(response.getContentAsByteArray());
        assertEquals("0", result.path("code").asText());
        assertFalse(result.toString().contains("never-show"));
        return result.path("data");
    }

    private void member(String project,
        String username,
        String role) throws Exception {
        call("admin",
            put(ADMIN + "/projects/" + project),
            mapper
                .createObjectNode()
                .put("username", username)
                .put("role", role),
            200);
    }

    private Map<String, String> request() {
        Document exported = transfer.export("alpha", "YAML");
        return Map.of("expectedRevision",
            "r1",
            "format",
            "YAML",
            "content",
            exported.content());
    }

    private Map<String, Object> decision(JsonNode draft) {
        return Map.of("approved",
            true,
            "expectedRevision",
            "r1",
            "digest",
            draft.path("digest").asText(),
            "note",
            "同意");
    }

    @Test
    void deniesAnonymousGlobalAndCrossProjectAccessAndCascadesGrants() throws Exception {
        call(null, get(SCOPE), null, 401);
        call("dev", get(ADMIN), null, 403);
        call("dev", get("/api/admin/upstream/projects"), null, 403);
        call("dev", get("/api/admin/workflow-library/templates"), null, 403);
        call("dev",
            put(ADMIN + "/projects/alpha"),
            Map.of("username", "dev", "role", "DEVELOPER"),
            403);
        call("admin",
            put(ADMIN + "/projects/alpha"),
            Map.of("username", "dev", "role", "ADMIN"),
            400);
        call("admin",
            put(ADMIN + "/projects/alpha"),
            Map.of("username", "admin", "role", "DEVELOPER"),
            400);
        call("admin",
            put(ADMIN + "/projects/alpha"),
            Map.of("username", "missing", "role", "DEVELOPER"),
            400);
        call("admin", put(ADMIN + "/projects/alpha"), null, 403);
        assertEquals(0, call("dev", get(SCOPE), null, 200).size());
        member("beta", "other", "DEVELOPER");
        member("alpha", "observer", "VIEWER");
        member("alpha", "dev", "DEVELOPER");
        assertEquals(1, call("dev", get(SCOPE), null, 200).size());
        assertEquals(2, call("admin", get(SCOPE), null, 200).size());
        assertEquals(3,
            call("admin", get(ADMIN), null, 200).path("members").size());
        call("dev", get(SCOPE + "/beta"), null, 403);
        call("dev", get(SCOPE + "/missing"), null, 403);
        call("observer", post(DRAFTS), request(), 403);
        call("other", post(DRAFTS), request(), 403);
        call("dev",
            post(DRAFTS),
            Map.of("expectedRevision", "r1", "content", "{}", "format", "JSON"),
            400);
        JsonNode draft = call("dev", post(DRAFTS), request(), 200);
        String id = draft.path("id").asText();
        assertEquals(1,
            call("observer", get(SCOPE + "/alpha"), null, 200)
                .path("drafts")
                .size());
        call("observer", get(DRAFTS + "/" + id), null, 403);
        call("other", get(SCOPE + "/beta/drafts/" + id), null, 403);
        call("dev", get(DRAFTS + "/" + id), null, 200);
        member("alpha", "dev", null);
        call("dev", get(DRAFTS + "/" + id), null, 403);
        call("dev", post(DRAFTS), request(), 403);
        assertEquals(0, call("dev", get(SCOPE), null, 200).size());
        db.update("DELETE FROM upstream_projects WHERE id='alpha'");
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM spk_member_drafts",
                Integer.class));
        assertEquals(1,
            call("admin", get(ADMIN), null, 200).path("members").size());
    }

    @Test
    void immutableReviewRequiresIndependentReviewerMatchingRevisionDigestAndProject() throws Exception {
        member("alpha", "dev", "DEVELOPER");
        member("alpha", "review", "REVIEWER");
        member("beta", "review", "REVIEWER");
        JsonNode draft = call("dev", post(DRAFTS), request(), 200);
        String id = draft.path("id").asText();
        String path = DRAFTS + "/" + id;
        Map<String, Object> approve = decision(draft);
        call("review", post(DRAFTS), request(), 403);
        call("review",
            post(SCOPE + "/beta/drafts/" + id + "/review"),
            approve,
            403);
        call("review",
            post(path + "/review"),
            Map.of("expectedRevision",
                "r1",
                "digest",
                "wrong",
                "approved",
                true),
            409);
        call("dev", post(path + "/review"), approve, 403);
        member("alpha", "dev", "REVIEWER");
        call("dev", post(path + "/review"), approve, 403);
        assertEquals("APPROVED",
            call("review", post(path + "/review"), approve, 200)
                .path("status")
                .asText());
        call("review", post(path + "/review"), approve, 409);
        JsonNode accepted = call("admin", get(path), null, 200);
        assertEquals(approve.get("digest"),
            transfer
                .inspect(accepted.path("content").asText(),
                    accepted.path("format").asText())
                .digest());
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM upstream_workflow_runs",
                Integer.class));
        assertEquals("r1",
            db.queryForObject("SELECT revision FROM upstream_workflows WHERE project_id='alpha'",
                String.class));
        JsonNode another = call("admin", post(DRAFTS), request(), 200);
        db.update("UPDATE upstream_workflows SET revision='r2' WHERE project_id='alpha'");
        call("review",
            post(DRAFTS + "/" + another.path("id").asText() + "/review"),
            decision(another),
            409);
        call("admin", post(DRAFTS), request(), 409);
    }

    @Test
    void namedApprovalNeedsCurrentProjectReviewRightsEvenAfterLastMemberRemoved() throws Exception {
        db.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at)
            VALUES ('run','alpha','r1','[{"id":"check","name":"审核","kind":"APPROVAL","value":"WORKFLOW","after":[],
            "settings":{"approval":{"mode":"MANUAL","approver":"review"}}}]','{"ref":"v1"}','QUEUED',0,1,-100)
            """);
        workflows.executeNext();
        String inbox = "/api/account/workflow-approvals";
        String path = inbox + "/alpha/run/check";
        assertEquals(1,
            call("review", get(inbox), null, 200).path("total").asInt());
        call("review", get(path), null, 200);
        member("alpha", "review", "VIEWER");
        assertEquals(0,
            call("review", get(inbox), null, 200).path("total").asInt());
        call("review", get(path), null, 403);
        member("alpha", "review", "REVIEWER");
        assertEquals(1,
            call("review", get(inbox), null, 200).path("total").asInt());
        call("review", get(path), null, 200);
        db.update("UPDATE upstream_workflows SET revision='r2' WHERE project_id='alpha'");
        call("review", post(path), Map.of("approved", true), 403);
        db.update("UPDATE upstream_workflows SET revision='r1' WHERE project_id='alpha'");
        member("alpha", "review", null);
        assertTrue(call("admin", get(ADMIN), null, 200)
                .path("projects")
                .get(0)
                .path("managed")
                .asBoolean());
        assertEquals(0,
            call("review", get(inbox), null, 200).path("total").asInt());
        call("review", get(path), null, 403);
        call("review", post(path), Map.of("approved", true), 403);
        member("alpha", "review", "REVIEWER");
        call("review", post(path), Map.of("approved", true), 200);
    }

    private DeviceInputDto config(String environment) {
        return new DeviceInputDto("测试",
            environment,
            "",
            "shell.invalid",
            "",
            22,
            "sample",
            "PASSWORD",
            5,
            true,
            0,
            "never-show");
    }

    private Map<String, Object> grant(boolean view,
        boolean terminal,
        boolean confirm) {
        return Map.of("username",
            "dev",
            "view",
            view,
            "terminal",
            terminal,
            "confirmTerminal",
            confirm);
    }

    private Map<String, Object> open(String password) {
        return Map.of("password",
            password,
            "host",
            "shell.invalid",
            "username",
            "sample",
            "port",
            22,
            "environment",
            "TEST",
            "fingerprint",
            FINGERPRINT);
    }

    @Test
    void aNewlyAuthorizedMemberCannotReadAnEarlierEndpointsSnapshot() throws Exception {
        String id = devices.save(null, config("TEST")).id();
        String grants = ADMIN + "/devices/" + id;
        db.update("""
            UPDATE spk_devices SET last_attempt_at=10,last_sync_at=10,
                snapshot_json='{"model":"earlier-model","packages":[{"packageId":"demo","version":"1","status":"RUNNING"}]}'
            WHERE id=?
            """,
            id);
        call("admin", put(grants), grant(true, false, false), 200);
        assertEquals("earlier-model",
            call("dev", get(DEVICE), null, 200).get(0).path("model").asText());
        devices.save(id,
            new DeviceInputDto("新地址",
                "TEST",
                "",
                "other-nas.invalid",
                "",
                22,
                "sample",
                "PASSWORD",
                5,
                true,
                0,
                null));
        assertEquals(0, call("dev", get(DEVICE), null, 200).size());
        call("admin", put(grants), grant(true, false, false), 200);
        JsonNode before = call("dev", get(DEVICE), null, 200).get(0);
        assertEquals("NEVER", before.path("status").asText());
        assertEquals(0, before.path("packages").size());
        assertFalse(before.toString().contains("earlier-model"));
        db.update("UPDATE spk_devices SET last_attempt_at=20,error='OFFLINE' WHERE id=?",
            id);
        JsonNode failed = call("dev", get(DEVICE), null, 200).get(0);
        assertEquals("OFFLINE", failed.path("status").asText());
        assertEquals(0, failed.path("packages").size());
        assertFalse(failed.toString().contains("earlier-model"));
    }

    @Test
    void reportsCannotRestoreSshAccessOrExposeInventoryAfterAddressChange() throws Exception {
        String id = devices.save(null, config("TEST")).id();
        String grants = ADMIN + "/devices/" + id;
        String shell = DEVICE + "/" + id + "/terminal/open";
        when(ssh.probe(any())).thenReturn(new DeviceProbeDto("shell.invalid", FINGERPRINT, 1, false));
        when(ssh.inventory(any())).thenThrow(new DeviceException(DeviceErrorCode.AUTH));
        devices.trust(id, FINGERPRINT);
        String proof = AgentCredential.digest("agent_" + "c".repeat(43));
        agents.pair(id, AgentCredential.digest(agents.issue(id).code()), proof);
        List<String> capabilities = List.of("heartbeat", "inventory-v1");
        String contents =
            "DSM|synology_r1000_923+|7.2-64570\nSPACE|108000\nPORTS|1\nPKG|prior|Suite|1.0|RUNNING|101\nEND\n";
        long at = System.currentTimeMillis() - 10000;
        agents.report(id, proof, capabilities, at, contents);
        agents.sync(id);
        call("admin", put(grants), grant(true, true, true), 200);
        assertEquals("prior",
            call("dev", get(DEVICE), null, 200)
                .at("/0/packages/0/packageId")
                .asText());
        assertEquals("OFFLINE", devices.sync(id).status());
        db.update("UPDATE spk_devices SET last_attempt_at=? WHERE id=?",
            at + 1000,
            id);
        agents.report(id, proof, capabilities, at + 2000, contents);
        assertEquals("OFFLINE", devices.get(id).status());
        call("dev", post(shell), open("temporary-scope-password"), 403);

        devices.save(id,
            new DeviceInputDto("新地址",
                "TEST",
                "",
                "other-nas.invalid",
                "",
                22,
                "sample",
                "PASSWORD",
                5,
                true,
                0,
                null));
        assertEquals(0, call("dev", get(DEVICE), null, 200).size());
        call("admin", put(grants), grant(true, false, false), 200);
        assertEquals("OFFLINE", devices.sync(id).status());
        db.update("UPDATE spk_devices SET last_attempt_at=? WHERE id=?",
            at + 3000,
            id);
        agents.report(id, proof, capabilities, at + 4000, contents);
        JsonNode memberView = call("dev", get(DEVICE), null, 200).get(0);
        assertEquals("OFFLINE", memberView.path("status").asText());
        assertEquals(0, memberView.path("packages").size());
        assertFalse(memberView.toString().contains("prior"));
    }

    @Test
    void deviceInventoryAndTrustedTestShellAreSeparateAndRevocationClosesNow() throws Exception {
        member("alpha", "dev", "DEVELOPER");
        DeviceDto prod = devices.save(null, config("PRODUCTION"));
        DeviceDto test = devices.save(null, config("TEST"));
        String id = test.id();
        String grants = ADMIN + "/devices/" + id;
        String shell = DEVICE + "/" + id + "/terminal";
        assertEquals(0, call("dev", get(DEVICE), null, 200).size());
        call("admin", put(grants), grant(false, true, true), 400);
        call("dev",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
        verifyNoInteractions(ssh);
        when(ssh.probe(any())).thenReturn(new DeviceProbeDto("shell.invalid", FINGERPRINT, 1, false));
        devices.trust(prod.id(), FINGERPRINT);
        devices.trust(id, FINGERPRINT);
        db.update("""
            UPDATE spk_devices SET last_attempt_at=10,last_sync_at=10,snapshot_json='{"model":"test-model","packages":[{"packageId":"demo","version":"1","status":"RUNNING","ports":[1234]}],"ports":[1234]}'
            WHERE id=?
            """,
            id);
        call("admin",
            put(ADMIN + "/devices/" + prod.id()),
            grant(true, true, true),
            400);
        call("admin", put(grants), grant(true, true, false), 400);
        call("admin", put(grants), grant(true, false, false), 200);
        JsonNode visible = call("dev", get(DEVICE), null, 200).get(0);
        assertEquals("demo",
            visible.path("packages").get(0).path("packageId").asText());
        assertFalse(visible.toString().contains("shell.invalid"));
        assertFalse(visible.toString().contains("1234"));
        assertFalse(visible.toString().contains(FINGERPRINT));
        call("dev",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
        call("admin", put(grants), grant(false, true, true), 200);
        JsonNode shellView = call("dev", get(DEVICE), null, 200).get(0);
        assertEquals(FINGERPRINT, shellView.path("fingerprint").asText());
        assertEquals(0, shellView.path("packages").size());
        assertFalse(shellView.toString().contains("test-model"));
        call("dev", get("/api/admin/devices"), null, 403);
        call("dev", get("/api/admin/devices/" + id), null, 403);
        call("dev",
            post("/api/admin/devices/" + id + "/terminal/open"),
            open("temporary-scope-password"),
            403);
        call("dev", get(shell + "/history"), null, 403);
        call("dev", post(shell + "/revoke/unknown"), Map.of(), 403);
        call("dev", post(shell + "/open"), open("incorrect"), 403);
        call("other",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
        MockHttpSession browser = new MockHttpSession();
        Session remote = mock(Session.class);
        ChannelShell channel = mock(ChannelShell.class);
        when(ssh.openTrustedSession(any())).thenReturn(remote);
        when(remote.getHost()).thenReturn("shell.invalid");
        when(remote.openChannel("shell")).thenReturn(channel);
        when(channel.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(channel.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        JsonNode connection = call("dev",
            post(shell + "/open").session(browser),
            open("temporary-scope-password"),
            200);
        String auditId = connection.path("id").asText();
        Map<String, Object> input = Map.of("id",
            auditId,
            "cols",
            80,
            "rows",
            24,
            "input",
            "");
        call("dev", post(shell + "/exchange"), input, 409);
        call("dev", post(shell + "/exchange").session(browser), input, 200);
        call("admin", put(grants), grant(false, false, false), 200);
        verify(remote).disconnect();
        assertEquals(1,
            db.queryForObject("SELECT count(*) FROM spk_terminal_audit WHERE actor='dev' AND outcome='REVOKED'",
                Integer.class));
        assertEquals(0, call("dev", get(DEVICE), null, 200).size());
        call("dev", post(shell + "/exchange").session(browser), input, 409);
        call("admin", put(grants), grant(true, true, true), 200);
        db.update("UPDATE spk_devices SET error='连接失败' WHERE id=?", id);
        call("dev",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
        db.update("UPDATE spk_devices SET error=NULL,fingerprint=? WHERE id=?",
            "SHA256:" + "T".repeat(43),
            id);
        call("dev",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
        assertFalse(call("dev", get(DEVICE), null, 200)
                .get(0)
                .path("terminal")
                .asBoolean());
        devices.save(id, config("PRODUCTION"));
        assertEquals(0, call("dev", get(DEVICE), null, 200).size());
        call("dev",
            post(shell + "/open"),
            open("temporary-scope-password"),
            403);
    }
}

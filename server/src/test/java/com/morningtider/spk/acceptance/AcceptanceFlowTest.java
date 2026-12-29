package com.morningtider.spk.acceptance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.acceptance.component.AcceptanceAlerts;
import com.morningtider.spk.acceptance.component.AcceptanceQueue;
import com.morningtider.spk.acceptance.component.AcceptanceRecords;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.dto.AcceptanceTaskDto;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.execution.NasAcceptanceExecutor;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.acceptance.service.AcceptanceAdminService;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceInventoryDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 真实 SQLite、Spring Security、制品校验、SSH 快照预检和设备任务队列，替换外部 NAS。
 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=isolated-acceptance-password",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEVICE_MASTER_KEY=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    })
@AutoConfigureMockMvc
@Transactional
class AcceptanceFlowTest {

    private static final byte[] ICON = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAYAAACqaXHeAAAAmUlEQVR4nO3QMREAIBDAsNeAOSTgXwHIyECH7L3OOvv+bHSA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AFaA3SA1gAdoDVAB2gN0AHaAwJx8aUlCh4YAAAAAElFTkSuQmCC");

    private static final String PASSWORD = "isolated-acceptance-password";
    private static final String BASE = "/api/admin/acceptance";
    private static final String GROUP = """
    {"groupName":"lab","mode":"INSTALL","timeoutSeconds":600}
    """;

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry config) {
        config.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + temp.resolve("tasks.db"));
        config.add("platform.storage", () -> temp.resolve("spk").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            temp.resolve("deps").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            temp.resolve("images").toString());
    }

    @Resource
    private AcceptanceQueue queue;

    @Resource
    private AcceptanceRecords records;

    @Resource
    private AcceptanceService service;

    @Resource
    private AcceptanceAdminService admin;

    @Resource
    private AcceptanceAlerts alerts;

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private DeviceService devices;

    @Resource
    private PackageStore store;

    @Resource
    private JdbcTemplate db;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @MockitoBean
    private DeviceSshClient ssh;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private SqlSession sql;

    @MockitoBean
    private NasAcceptanceExecutor nas;

    private String policy;
    private String device;
    private SpkArtifactDto artifact;
    private String installed;
    private Long space = 64000000L;

    @BeforeEach
    void setup() throws Exception {
        db.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES ('project','test','https://example.org/repo','BRANCH','main','')");
        db.update("INSERT INTO spk_build_pipeline_revisions(id,project_id,template,image,work_directory,artifact_path,package_info,service_script) VALUES ('build','project','','','','','','')");
        run("run");
        artifact = candidate();
        db.update("UPDATE spk_artifact_origins SET kind='BUILD',run_id='run',trigger_kind='AUTO',project_id='project',build_revision_id='build' WHERE artifact_id=?",
            artifact.getId());
        device = addDevice("TEST", "lab", "one", "a");
        policy = json.writeValueAsString(Map.of("deviceId", device, "mode", "INSTALL", "timeoutSeconds", 600));
        when(ssh.inventory(any())).thenAnswer(call -> {
            DeviceDo target = call.getArgument(0);
            return new DeviceInventoryDto(target.getHost(),
                new DeviceSnapshotDto("synology_geminilake_920+",
                    "geminilake",
                    "7.2-66666",
                    space,
                    List.of(),
                    installed == null
                        ? List.of()
                        : List.of(new DevicePackageDto("demo",
                                  "demo",
                                  installed,
                                  "RUNNING",
                                  List.of()))));
        });
        when(nas.execute(any(), any())).thenAnswer(call -> {
            Runnable permit = call.getArgument(1);
            permit.run();
            permit.run();
            installed = "2.0";
            return List.of(new Check("设备回执", "通过", "通过", "PASS"));
        });
    }

    @Test
    void workflowThroughRealAuthorizationPreflightAndFinalPublication() throws Exception {
        db.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED'");
        db.update("UPDATE upstream_projects SET source='WORKSPACE',repository='',ref_name='' WHERE id='project'");
        ArrayNode steps = (ArrayNode) json.readTree("""
            [{"id":"draft","kind":"RESOURCE","value":"UPLOAD","after":[],
              "values":{"inputs":[{"name":"artifactId","type":"STRING","literal":"%s"}],"outputs":[]}},
             {"id":"verify","kind":"VERIFY_SPK","targetArchitecture":"geminilake","value":"7.4-90080","after":["draft"]},
             {"id":"nas","kind":"DEVICE_ACCEPTANCE","after":["verify"],"input":"verify"},
             {"id":"approval","kind":"APPROVAL","after":["nas"]},
             {"id":"publish","kind":"PUBLISH","after":["approval"]}]
             """.formatted(artifact.getId()));
        ((ObjectNode) steps.get(2)).put("value", policy);
        ObjectNode draft = json.createObjectNode().put("scheduled", false);
        draft.set("steps", steps);
        workflow.save("project",
            json.treeToValue(draft, UpstreamWorkflowDto.class),
            "admin");
        String flow = workflow
            .startForEvent("project", UUID.randomUUID().toString())
            .id();
        for (int i = 0; i < 3; i++) workflow.executeNext();
        assertFalse(admin.recent(flow).isEmpty(), () ->
            workflow.readRun("project", flow).toString());
        assertThrows(ArtifactException.class, () ->
            store.state(artifact.getId(), "APPROVED", "admin"));
        authorize(admin.recent(flow).getFirst());
        queue.execute(queue.claim());
        assertEquals("PASSED", admin.recent(flow).getFirst().state());
        db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json, '$.nas.readyAt', 0) WHERE run_id=?",
            flow);
        db.update("UPDATE upstream_workflow_runs SET available_at=0 WHERE id=?",
            flow);
        sql.clearCache();
        workflow.executeNext();
        workflow.executeNext();
        workflow.decide("project",
            flow,
            "approval",
            "admin",
            new ApprovalDecision(true, "已检查自动验收证据"));
        workflow.executeNext();
        assertEquals("PUBLISHED",
            store.find(artifact.getId(), false).getState(),
            () -> workflow.readRun("project", flow).toString());
        service.requireCompleted(flow, "nas", artifact.getId(), policy);
    }

    private void run(String id) {
        db.update("INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at) VALUES (?,'project','rev','[]','{}','WAITING',1,0,0)",
            id);
    }

    private SpkArtifactDto candidate() throws Exception {
        String info =
            "package=\"demo\"\nversion=\"2.0\"\narch=\"x86_64\"\nos_min_ver=\"7.0-40000\"\n";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            for (String name : List.of("INFO",
                "package.tgz",
                "PACKAGE_ICON.PNG")) {
                byte[] data = name.equals("INFO")
                    ? info.getBytes(StandardCharsets.UTF_8)
                    : name.equals("PACKAGE_ICON.PNG")
                      ? ICON
                      : payload.toByteArray();
                TarArchiveEntry entry = new TarArchiveEntry(name);
                entry.setSize(data.length);
                tar.putArchiveEntry(entry);
                tar.write(data);
                tar.closeArchiveEntry();
            }
        }
        return store.upload(new MockMultipartFile("file", bytes.toByteArray()));
    }

    private String addDevice(String env,
        String group,
        String name,
        String key) {
        String host = name + ".example";
        String id = devices
            .save(null,
                new DeviceInputDto(name,
                    env,
                    group,
                    host,
                    "",
                    22,
                    "tester",
                    "PASSWORD",
                    8,
                    true,
                    0,
                    "test-credential"))
            .id();
        String pin = "SHA256:" + key.repeat(43);
        when(ssh.probe(any())).thenReturn(new DeviceProbeDto(host, pin, 1L, false));
        return devices.trust(id, pin).id();
    }

    private AcceptanceStatus tick() {
        return service.tick("project",
            "run",
            "verify",
            artifact.getId(),
            policy);
    }

    private AcceptanceTaskDto task() {
        return admin.recent("run").getFirst();
    }

    private void authorize(AcceptanceTaskDto task) {
        assertEquals("QUEUED",
            admin
                .authorize(task.id(),
                    "admin",
                    PASSWORD,
                    task.revision(),
                    task.host(),
                    task.sha256())
                .state());
    }

    private void gate() {
        service.requirePassed("run", "verify", artifact.getId(), policy);
    }

    @Test
    void firstInstallIsIdempotentAndBindsEvidenceToPolicyAndRevision() {
        assertEquals("WAITING", tick().state());
        assertNull(queue.claim());
        assertEquals("WAITING", tick().state());
        assertEquals(1, admin.recent("run").size());
        assertThrows(AcceptanceException.class, this::gate);
        authorize(task());
        queue.execute(queue.claim());
        assertEquals("PASSED", task().state(), () -> task().toString());
        assertEquals("PASSED", tick().state());
        assertNull(queue.claim());
        verify(nas, times(1)).execute(any(), any());
        gate();
        assertThrows(AcceptanceException.class, () ->
            service.requirePassed("run", "verify", artifact.getId(), GROUP));
        assertThrows(AcceptanceException.class, () ->
            service.requirePassed("run", "wrong", artifact.getId(), policy));
        AcceptanceTaskDo row = records.get(task().id());
        row.setCompletedAt(System.currentTimeMillis() - 86400001L);
        tasks.updateById(row);
        assertThrows(AcceptanceException.class, this::gate);
    }

    @Test
    void deviceLockSpansRunsAndSecondInstallCannotOverwrite() {
        tick();
        authorize(task());
        AcceptanceTaskDo first = queue.claim();
        run("other");
        service.tick("project", "other", "verify", artifact.getId(), policy);
        authorize(admin.recent("other").getFirst());
        assertNull(queue.claim());
        queue.execute(first);
        AcceptanceTaskDo second = queue.claim();
        assertNotNull(second);
        queue.execute(second);
        assertEquals("FAILED", admin.recent("other").getFirst().state());
        verify(nas, times(1)).execute(any(), any());
    }

    @Test
    void upgradeRequiresExactPriorVersionAndEvidence() {
        policy = GROUP.replace("\"INSTALL\"",
            "\"UPGRADE\",\"baseline\":\"1.0\",\"dataPaths\":[\"config/check.txt\"],\"checkBackup\":true");
        installed = "1.0";
        tick();
        authorize(task());
        queue.execute(queue.claim());
        assertEquals("PASSED", task().state(), () -> task().toString());
        assertEquals("1.0", task().installedVersion());
        installed = "3.0";
        devices.sync(device);
        assertThrows(AcceptanceException.class, this::gate);
    }

    @Test
    void mixedProductionGroupAndAliasAreRefused() {
        addDevice("PRODUCTION", "lab", "other", "a");
        assertThrows(AcceptanceException.class, this::tick);
        policy = GROUP;
        assertThrows(AcceptanceException.class, this::tick);
        assertTrue(admin.recent(null).isEmpty());
    }

    @Test
    void allTargetsMustBeAuthorizedAndCannotBeChanged() {
        addDevice("TEST", "lab", "two", "b");
        policy = GROUP;
        tick();
        assertEquals(2, admin.recent("run").size());
        authorize(task());
        assertNull(queue.claim());
        addDevice("TEST", "lab", "three", "c");
        assertThrows(AcceptanceException.class, this::tick);
        service.cancel("run");
        assertTrue(admin
                .recent("run")
                .stream()
                .allMatch(t -> "CANCELLED".equals(t.state())));
    }

    @Test
    void missingCapacityOrBadDigestPreventsAnyTransfer() throws Exception {
        space = null;
        tick();
        authorize(task());
        queue.execute(queue.claim());
        assertEquals("FAILED", tick().state());
        assertTrue(task()
                .checks()
                .stream()
                .anyMatch(c -> "UNKNOWN".equals(c.verdict())));
        run("other");
        service.tick("project", "other", "verify", artifact.getId(), policy);
        authorize(admin.recent("other").getFirst());
        space = 64000000L;
        Files.write(store.verifyFile(artifact.getId()).file(),
            new byte[] { 42 });
        queue.execute(queue.claim());
        assertEquals("FAILED", admin.recent("other").getFirst().state());
        verify(nas, never()).execute(any(), any());
    }

    @Test
    void rejectsInvalidPoliciesAndManualOrigins() {
        for (String invalid : List.of("null",
            "{}",
            "{}{}",
            GROUP.replace("600", "1"),
            GROUP.replace("600", "600.5"),
            GROUP.replace("600", "600,\"timeoutSeconds\":900"),
            GROUP.replace("600", "600,\"script\":\"echo\""),
            GROUP.replace("600", "600,\"dataPaths\":[\"../etc\"]"),
            GROUP.replace("600",
                "600,\"healthPort\":80,\"healthPath\":\"//x\""),
            GROUP.replace("INSTALL", "UPGRADE"))) {
            assertThrows(AcceptanceException.class,
                () -> service.validate(invalid),
                invalid);
        }
        db.update("UPDATE spk_artifact_origins SET kind='MANUAL'");
        assertThrows(AcceptanceException.class, this::tick);
    }

    @Test
    void disconnectAndServiceRestartOnlyReview() {
        tick();
        authorize(task());
        AcceptanceTaskDo held = queue.claim();
        records.advance(held, "INSTALLING", "传输中");
        queue.recover();
        queue.recover();
        assertEquals("REVIEW", task().state());
        assertEquals("FAILED", tick().state());
        assertNull(queue.claim());
        verify(nas, never()).execute(any(), any());
        alerts.report();
        alerts.report();
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM spk_platform_events WHERE category='OPERATIONS' AND outcome='ACCEPTANCE_REVIEW' AND subject_id=?",
                Integer.class,
                task().id()));
        verify(nas, times(1)).review(any());
        assertThrows(AcceptanceException.class, this::gate);
    }

    @Test
    void lostConnectionReviewsWithoutAutoPassing() {
        doAnswer(call -> {
            Runnable permit = call.getArgument(1);
            permit.run();
            return List.of(new Check("连接", "正常", "断开", "UNKNOWN"));
        })
            .when(nas)
            .execute(any(), any());
        tick();
        authorize(task());
        queue.execute(queue.claim());
        verify(nas).review(any());
        assertEquals("REVIEW", task().state());
        assertEquals("FAILED", tick().state());
    }

    @Test
    void cancelDuringMutationDoesNotPermitNextCommand() {
        doAnswer(call -> {
            Runnable permit = call.getArgument(1);
            permit.run();
            service.cancel("run");
            permit.run();
            throw new AssertionError("撤回后绝不能继续执行");
        })
            .when(nas)
            .execute(any(), any());
        tick();
        authorize(task());
        queue.execute(queue.claim());
        assertEquals("REVIEW", task().state());
        assertThrows(AcceptanceException.class, this::gate);
        assertNull(queue.claim());
    }

    @Test
    void expiredAndRevokedAuthorizationDoNotWrite() {
        tick();
        authorize(task());
        AcceptanceTaskDo row = records.get(task().id());
        row.setDeadline(0);
        tasks.updateById(row);
        assertNull(queue.claim());
        alerts.report();
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM spk_platform_events WHERE category='OPERATIONS' AND outcome='ACCEPTANCE_FAILED' AND subject_id=?",
                Integer.class,
                task().id()));
        assertEquals("FAILED", task().state());
        run("next");
        service.tick("project", "next", "verify", artifact.getId(), policy);
        authorize(admin.recent("next").getFirst());
        devices.delete(device);
        assertNull(queue.claim());
        verify(nas, never()).execute(any(), any());
    }

    @Test
    void apiRequiresCsrfPasswordHostDigestAndFreshRevision() throws Exception {
        tick();
        AcceptanceTaskDto task = task();
        String url = BASE + "/" + task.id() + "/authorize";
        Cookie csrf = mvc
            .perform(get("/api/public/csrf"))
            .andReturn()
            .getResponse()
            .getCookie("XSRF-TOKEN");
        MockHttpSession session = (MockHttpSession) mvc
            .perform(post("/api/login")
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .param("username", "admin")
                    .param("password", PASSWORD))
            .andExpect(status().isOk())
            .andReturn()
            .getRequest()
            .getSession(false);
        mvc.perform(get(BASE)).andExpect(status().isUnauthorized());
        String body = mvc
            .perform(get(BASE).session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(task.id()))
            .andReturn()
            .getResponse()
            .getContentAsString();
        for (String hidden : List.of("ciphertext",
            "identityHash",
            "deviceKey",
            "test-credential",
            PASSWORD))
            assertFalse(body.contains(hidden));
        String valid = json.writeValueAsString(Map.of("password",
                PASSWORD,
                "revision",
                task.revision(),
                "host",
                task.host(),
                "sha256",
                task.sha256()));
        mvc.perform(post(url)
                .session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(valid)).andExpect(status().isForbidden());
        for (String field : List.of(PASSWORD, task.host(), task.sha256())) {
            mvc.perform(post(url)
                    .session(session)
                    .cookie(csrf)
                    .header("X-XSRF-TOKEN", csrf.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(valid.replace(field, "invalid"))).andExpect(status().isForbidden());
        }
        mvc.perform(post(url)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(valid))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        mvc.perform(post(url)
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content(valid)).andExpect(status().isConflict());
        mvc.perform(post(BASE + "/" + task.id() + "/cancel")
                .session(session)
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("CANCELLED"));
        assertEquals("FAILED", tick().state());
    }
}

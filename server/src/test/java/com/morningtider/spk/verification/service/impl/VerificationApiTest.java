package com.morningtider.spk.verification.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.dto.AiProviderDto;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.verification.dto.VerificationDto.Report;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.service.VerificationService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 使用真实权限、路由和数据库，临时命令模拟隔离工具。 */
@SpringBootTest(properties = {
        "platform.admin-password=upstream-acceptance-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.local-build.python=python3",
    })
@AutoConfigureMockMvc
class VerificationApiTest {

    @TempDir
    static Path root;

    @Autowired
    MockMvc mvc;

    @Autowired
    VerificationService service;

    @Autowired
    JdbcTemplate db;

    @Autowired
    ObjectMapper mapper;

    @MockitoBean
    AiProviderService providers;

    @MockitoBean
    PackageStore packages;

    private static final String URL =
        "/api/admin/upstream/projects/example/auto-acceptance";
    private static final String SHA = "ab".repeat(32);
    private Target target;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("platform.storage", () -> root.resolve("spk").toString());
        registry.add("platform.local-build.enabled", () -> "false");
        registry.add("platform.local-build.tools-directory", () ->
            root.resolve("no-build-tools").toString());
        registry.add("SPK_VERIFY_TOOLS", () -> root.toString());
        registry.add("SPK_VERIFY_PYTHON", () -> "python3");
        registry.add("SPK_VERIFY_DOCKER_BIN", () -> root.toString());
        registry.add("SPK_VERIFY_DOCKER_HOST",
            () -> "unix:///test/docker.sock");
        registry.add("platform.local-build.state-directory", () ->
            root.resolve("state").toString());
    }

    @BeforeEach
    void setup() throws Exception {
        Files.writeString(root.resolve("sspks_acceptance.py"),
            VerificationToolTest.WRITER);
        Path file = Files.writeString(root.resolve("artifact.spk"), "fixture");
        target = new Target(file, "artifact", SHA, "example", "1.0-1");
        db.update("DELETE FROM spk_verification_reports");
        db.update("DELETE FROM spk_verification_policies");
        db.update("INSERT OR IGNORE INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES ('example','example','sample/sample','BRANCH','main','main')");
        db.update("INSERT OR IGNORE INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at) VALUES('artifact','example','1.0-1','x86_64','example',?,10,'PUBLISHED','2026-01-01')",
            SHA);
        when(packages.verifyFile("artifact")).thenReturn(new SpkFileVerification("artifact", file, SHA, null));
    }

    @Test
    void releaseGateChecksFreshEvidenceFromSameRunOrCompletedChild() throws Exception {
        db.update("""
            INSERT INTO upstream_workflow_runs (id,project_id,revision,steps_json,candidate_json,state,next_step,artifact_id,created_at,available_at)
            VALUES ('release','example','1','[]','{}','WAITING',0,'artifact',10,10),
                   ('child','example','1','[]','{"parentRunId":"release"}','SUCCEEDED',0,'artifact',10,10)
            """);
        try {
            List<String> artifacts = List.of("artifact");
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("release", artifacts));
            service.verify("example", "other", target);
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("release", artifacts));
            service.verify("example", "child", target);
            service.requireEvidence("release", artifacts);
            service.save("example",
                0,
                mapper.createObjectNode().put("mode", "AUTO"),
                "admin");
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("release", artifacts));
            service.verify("example",
                "release",
                new Target(target.file(), null, SHA, "example", "1.0-1"));
            service.requireEvidence("release", artifacts);
            Files.writeString(root.resolve("sspks_acceptance.py"),
                VerificationToolTest.WRITER +
                    """
                    report['checks']=report['checks'][:1]
                    output.write_text(json.dumps(report))
                    """);
            Report incomplete = service.verify("example", "release", target);
            assertEquals("FAILED", incomplete.status());
            assertTrue(incomplete.message().contains("验收报告"));
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("release", artifacts));
            Files.writeString(root.resolve("sspks_acceptance.py"),
                "raise SystemExit(2)");
            assertEquals("FAILED",
                service.verify("example", "release", target).status());
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("release", artifacts));
            Files.writeString(root.resolve("sspks_acceptance.py"),
                VerificationToolTest.WRITER);
            service.run("example", 1, "artifact", "admin");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (System.nanoTime() < deadline &&
                    service
                        .read("example")
                        .reports()
                        .stream()
                        .anyMatch(row -> row.status().equals("RUNNING")))
                Thread.sleep(25);
            service.requireEvidence("release", artifacts);
        } finally {
            db.update("DELETE FROM upstream_workflow_runs WHERE project_id='example'");
        }
    }

    @Test
    void ordinaryWorkerBuildRequiresRestartEvidenceFromConfiguredVerifier() throws Exception {
        Path tool = root.resolve("sspks_acceptance.py");
        String script =
            VerificationToolTest.WRITER +
            """
            assert os.environ['PATH'].split(os.pathsep)[0] == str(Path(__file__).parent)
            assert os.environ['DOCKER_HOST'] == 'unix:///test/docker.sock'
            report.update(scope='CROSS',previousVersion='1.0-0',status='UNCOVERED')
            report['checks'].append(dict(id='extension',status='PASSED',detail='ok'))
            next(c for c in report['checks'] if c['id']=='backup')['status']='UNCOVERED'
            output.write_text(json.dumps(report))
            """;
        Files.writeString(tool, script);
        Report runtime = service.verify("example", "normal", target);
        assertEquals("UNCOVERED", runtime.status());
        assertTrue(runtime.message().contains("跨版本升级，已验证应用启动和重启"));
        assertTrue(runtime.message().contains("1 项未覆盖"));
        Files.writeString(tool,
            script +
                """
                report['checks']=[c for c in report['checks'] if c['id']!='restart']
                output.write_text(json.dumps(report))
                """);
        assertEquals("FAILED",
            service.verify("example", "no-restart", target).status());
        Files.delete(tool);
        Report missing = service.verify("example", "missing", target);
        assertEquals("FAILED", missing.status());
        assertTrue(missing.message().contains("验收工具未就绪"));
    }

    @Test
    void distinguishesStaticOnlyFromRuntimeAndEnforcesSavedStartupPolicy() throws Exception {
        Report complete = service.verify("example", "runtime", target);
        assertEquals("PASSED", complete.status());
        assertTrue(complete.message().contains("已验证应用启动和重启"));
        assertTrue(complete.message().contains("未验证跨版本升级"));
        Files.writeString(root.resolve("sspks_acceptance.py"),
            VerificationToolTest.WRITER +
                """
                report.update(scope='STATIC',status='UNCOVERED',checks=report['checks'][:2])
                report['checks'][1]['status']='UNCOVERED'
                output.write_text(json.dumps(report))
                """);
        Report archive = service.verify("example", "static", target);
        assertEquals("UNCOVERED", archive.status());
        assertTrue(archive.message().contains("仅完成静态校验"));
        assertTrue(archive.message().contains("未启动应用"));
        assertFalse(archive.message().contains("验收通过"));

        ObjectNode required = mapper.createObjectNode().put("mode", "REQUIRED");
        service.save("example", 0, required, "admin");
        assertEquals("FAILED",
            service.verify("example", "required", target).status());
        ObjectNode entry = mapper.createObjectNode().put("mode", "AUTO");
        entry.putArray("entrypoint").add("bin/application");
        service.save("example", 1, entry, "admin");
        assertEquals("FAILED",
            service.verify("example", "explicit", target).status());
    }

    @Test
    void workflowRejectsAnEarlierReportAfterApprovalButDraftIsHarmless() {
        db.update("""
            INSERT INTO upstream_workflow_runs (id,project_id,revision,steps_json,candidate_json,state,next_step,artifact_id,created_at,available_at)
            VALUES ('fresh','example','1','[]','{}','WAITING',0,'artifact',10,10)
            """);
        try {
            Report report = service.verify("example", "fresh", target);
            List<String> ids = List.of("artifact");
            db.update("""
                INSERT INTO spk_trusted_binding_revisions(package_id,revision,source_hash,parameters,author,created_at,approved_by,approved_at)
                VALUES ('example',1,'abc','{}','initial',1,'admin',1),('example',2,'abc','{}','editor',2,NULL,NULL)
                """);
            service.requireEvidence("fresh", ids);
            db.update("UPDATE spk_trusted_binding_revisions SET approved_by='owner',approved_at=3 WHERE revision=2 AND package_id='example'");
            assertThrows(VerificationException.class, () ->
                service.requireEvidence("fresh", ids));
            db.update("INSERT INTO spk_trusted_binding_reports(report_id,package_id,revision) VALUES (?,'example',2)",
                report.id());
            service.requireEvidence("fresh", ids);
        } finally {
            db.update("DELETE FROM spk_verification_reports WHERE run_id='fresh'");
            db.update("DELETE FROM spk_trusted_binding_revisions WHERE package_id='example'");
            db.update("DELETE FROM upstream_workflow_runs WHERE id='fresh'");
        }
    }

    @Test
    void validatesAuthorizationRevisionProjectArtifactAndIndependentReplay() throws Exception {
        mvc.perform(get(URL).with(user("visitor").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get(URL).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.policy.mode").value("AUTO"))
            .andExpect(jsonPath("$.data.revision").value(0))
            .andExpect(jsonPath("$.data.available").value(true))
            .andExpect(jsonPath("$.data.artifact").doesNotExist());
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"revision":0,"policy":{"invalid":0}}
                    """)).andExpect(status().isBadRequest());
        String draft = """
        {"revision":0,"policy":{"mode":"AUTO","required":["archive"]}}
        """;
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft)).andExpect(status().isConflict());
        String preview = """
        {"revision":1,"policy":{"mode":"AUTO"},"artifactId":"artifact"}
        """;
        mvc.perform(post(URL + "/preview")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(preview)).andExpect(status().isConflict());
        Report performed = service.verify("example", "flow", target);
        assertEquals("PASSED", performed.status());
        assertTrue(performed.message().contains("未验证跨版本"));
        mvc.perform(post(URL + "/preview")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(preview))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("PREVIEW"));
        mvc.perform(get(URL).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.artifact.id").value("artifact"))
            .andExpect(jsonPath("$.data.reports.length()").value(1))
            .andExpect(jsonPath("$.data.reports[0].report.plan.required[0]").value("archive"));
        mvc.perform(post(URL + "/run")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"revision":1,"artifactId":"artifact"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("RUNNING"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (System.nanoTime() < deadline &&
                service
                    .read("example")
                    .reports()
                    .stream()
                    .anyMatch(row -> row.status().equals("RUNNING")))
            Thread.sleep(25);
        List<Report> rows = service.read("example").reports();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(row -> row.status().equals("PASSED")));
        assertEquals("PUBLISHED",
            db.queryForObject("SELECT state FROM spk_artifacts WHERE id='artifact'",
                String.class));
        Files.writeString(root.resolve("sspks_acceptance.py"),
            "raise SystemExit(2)");
        assertEquals("FAILED",
            service.verify("example", "flow2", target).status());
    }

    @Test
    void aiOnlySeesTypedMetadataAndValidatedPlansCanBeReused() throws Exception {
        Files.writeString(root.resolve("sspks_acceptance.py"),
            VerificationToolTest.WRITER +
                """
                if status=='PREVIEW':
                    report['plan'].setdefault('checks', [dict(id='read1',method='GET',path='/health',phase='VERIFY')])
                if status=='PASSED' and report['plan'].get('checks'):
                    report['checks'].append(dict(id='api',status='PASSED',detail='ok'))
                    for step in report['plan']['checks']:
                        report['checks'].append(dict(id='api.'+step['id'],status='PASSED',detail='ok'))
                    report['checks'].append(dict(id='sqlite',status='UNCOVERED',detail='not configured'))
                    report['status']='UNCOVERED'
                output.write_text(json.dumps(report))
                """);
        when(providers.list()).thenReturn(List.of(new AiProviderDto("fixture",
                    "model",
                    "https://example.invalid",
                    5,
                    true,
                    true,
                    false,
                    "OPENAI",
                    List.of())));
        ObjectNode config = mapper
            .createObjectNode()
            .put("ai", true)
            .put("port", 8080)
            .put("aiProvider", "fixture")
            .put("healthPath", "/sensitive");
        service.save("example", 0, config, "admin");
        ObjectNode choice = mapper
            .createObjectNode()
            .put("finish_reason", "stop");
        choice.putObject("message").put("content",
            """
            {"checks":[{"operation":0,"phase":"VERIFY"}]}
            """);
        when(providers.chatDraft(eq("example"), eq("fixture"), isNull(), any())).thenReturn(choice);
        Report first = service.verify("example", "flow1", target);
        assertEquals("GENERATED", first.aiStatus());
        assertEquals("UNCOVERED", first.status());
        assertTrue(first.message().contains("已验证应用启动和重启"));
        assertTrue(first.message().contains("1 项未覆盖"));
        assertFalse(first.message().contains("验收通过"));
        assertEquals("/health",
            first.report().plan().path("checks").get(0).path("path").asText());
        assertEquals("/private-route",
            first.report().plan().path("checks").get(1).path("path").asText());
        Report replay = service.verify("example", "flow2", target);
        assertEquals("REUSED", replay.aiStatus());
        ArgumentCaptor<ObjectNode> argument = ArgumentCaptor.forClass(ObjectNode.class);
        verify(providers).chatDraft(eq("example"),
            eq("fixture"),
            isNull(),
            argument.capture());
        String text = argument.getValue().toString();
        assertTrue(text.contains("READ"));
        assertFalse(text.contains("private-route"));
        assertFalse(text.contains("sensitive"));
        db.update("UPDATE spk_verification_reports SET report_json=json_remove(report_json,'$.checks[#-2]')");
        Report missing = service.verify("example", "flow-missing", target);
        assertEquals("GENERATED", missing.aiStatus());
        service.save("example", 1, config, "admin");
        choice.putObject("message").put("content",
            """
            {"checks":[{"operation":0,"phase":"VERIFY","path":"https://foreign.invalid"}]}
            """);
        Report invalid = service.verify("example", "flow3", target);
        assertEquals("REJECTED", invalid.aiStatus());
        assertFalse(invalid.report().plan().has("checks"));
    }

    private static final String TEMPLATES = "/api/admin/verification-templates";

    private String templateDraft(String name, long revision, int port) {
        return """
        {"revision":%d,"name":"%s","policy":{"required":["http"],"port":%d}}
        """.formatted(revision, name, port);
    }

    private String projectDraft(String id,
        long policyRevision,
        long templateRevision,
        int port) {
        return """
        {"revision":%d,"policy":{"required":["http"],"port":%d},"template":{"id":"%s","revision":%d}}
        """.formatted(policyRevision, port, id, templateRevision);
    }

    @Test
    void approvedModulesComposeInOrderAndCannotBeWeakened() throws Exception {
        String modules = TEMPLATES + "/compose";
        String first = createModule("process",
            "{\"required\":[\"process\"],\"mode\":\"REQUIRED\",\"port\":9012}");
        String second = createModule("image",
            "{\"checks\":[{\"id\":\"cover\",\"path\":\"/cover\",\"phase\":\"VERIFY\",\"media\":\"png\"}]}");
        String refs =
            "[{\"id\":\"" +
            first +
            "\",\"revision\":1},{\"id\":\"" +
            second +
            "\",\"revision\":1}]";
        mvc.perform(post(modules)
                .with(user("operator").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(refs)).andExpect(status().isConflict());
        for (String id : List.of(first, second)) {
            mvc.perform(post(TEMPLATES + "/" + id + "/1/approve")
                    .with(user("reviewer").roles("ADMIN"))
                    .with(csrf())).andExpect(status().isOk());
        }
        String json = mvc
            .perform(post(modules)
                    .with(user("operator").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(refs))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.checks[0].media").value("png"))
            .andExpect(jsonPath("$.data.mode").value("REQUIRED"))
            .andReturn()
            .getResponse()
            .getContentAsString();
        ObjectNode content = (ObjectNode) mapper.readTree(json).path("data");
        String combined = createModule("combined", content.toString());
        mvc.perform(post(TEMPLATES + "/" + combined + "/1/approve")
                .with(user("reviewer").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.composite").value(true));
        mvc.perform(get(TEMPLATES).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].composite").value(true))
            .andExpect(jsonPath("$.data[0].policy").doesNotExist())
            .andExpect(jsonPath("$.data[1].composite").value(false));
        mvc.perform(post(modules)
                .with(user("operator").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(refs.replace(first, combined))).andExpect(status().isBadRequest());
        content.remove("checks");
        mvc.perform(post(TEMPLATES)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"modified\",\"revision\":0,\"policy\":" +
                        content +
                        "}")).andExpect(status().isBadRequest());
        mvc.perform(post(modules)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(refs.replace(second, first))).andExpect(status().isBadRequest());
    }

    private String createModule(String name, String policy) throws Exception {
        String body =
            "{\"name\":\"" +
            name +
            "\",\"revision\":0,\"policy\":" +
            policy +
            "}";
        String saved = mvc
            .perform(post(TEMPLATES)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        return mapper.readTree(saved).path("data").path("id").asText();
    }

    @Test
    void reusableTemplateSnapshotsAllowOverridesWithoutChangingRunningProjects() throws Exception {
        db.update("INSERT OR IGNORE INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES ('alt','alt','sample/second','BRANCH','main','main')");
        mvc.perform(get(TEMPLATES).with(user("reader").roles("USER"))).andExpect(status().isForbidden());
        String draft = templateDraft("HTTP 验收", 0, 9000);
        mvc.perform(post(TEMPLATES)
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(draft)).andExpect(status().isForbidden());
        String result = mvc
            .perform(post(TEMPLATES)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(draft))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1))
            .andReturn()
            .getResponse()
            .getContentAsString();
        String id = mapper.readTree(result).path("data").path("id").asText();
        String path = TEMPLATES + "/" + id;
        mvc.perform(get(TEMPLATES).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].id").value(id))
            .andExpect(jsonPath("$.data[0].policy").doesNotExist());
        mvc.perform(get(path + "/99").with(user("admin").roles("ADMIN"))).andExpect(status().isNotFound());
        mvc.perform(get(URL + "/revisions/99").with(user("admin").roles("ADMIN"))).andExpect(status().isNotFound());
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(projectDraft(id, 0, 1, 8000))).andExpect(status().isConflict());
        mvc.perform(post(path + "/1/approve")
                .with(user("reviewer").roles("ADMIN"))
                .with(csrf())).andExpect(status().isOk());
        mvc.perform(post(path + "/1/approve")
                .with(user("other").roles("ADMIN"))
                .with(csrf())).andExpect(status().isConflict());
        mvc.perform(get(path + "/1").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.policy.port").value(9000))
            .andExpect(jsonPath("$.data.approvedBy").value("reviewer"));
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(projectDraft(id, 0, 1, 8000).replace("http", "archive"))).andExpect(status().isBadRequest());
        for (String project : List.of("example", "alt")) {
            int port = project.equals("example") ? 8000 : 8500;
            mvc.perform(put(URL.replace("example", project))
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(projectDraft(id, 0, 1, port)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.policy.port").value(port))
                .andExpect(jsonPath("$.data.history[0].templateId").value(id))
                .andExpect(jsonPath("$.data.history[0].templateRevision").value(1));
        }
        mvc.perform(put(path)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(templateDraft("HTTP v2", 1, 9900))).andExpect(status().isOk());
        mvc.perform(put(path)
                .with(user("stale").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(templateDraft("stale", 1, 1234))).andExpect(status().isConflict());
        mvc.perform(post(path + "/2/approve")
                .with(user("reviewer").roles("ADMIN"))
                .with(csrf())).andExpect(status().isOk());
        Report report = service.verify("example", "run-using-v1", target);
        assertEquals("PASSED", report.status());
        assertEquals(8000, report.report().plan().path("port").asInt());
        assertEquals(8500, service.read("alt").policy().path("port").asInt());
        mvc.perform(get(URL.replace("example", "alt") + "/revisions/1").with(user("reviewer").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.port").value(8500));
        mvc.perform(put(path)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(templateDraft("HTTP 验收", 2, 9000)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(3))
            .andExpect(jsonPath("$.data.approvedBy").doesNotExist());
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(projectDraft(id, 1, 2, 9900))).andExpect(status().isOk());
        mvc.perform(get(URL + "/revisions/1").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.port").value(8000));
        mvc.perform(put(URL)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(projectDraft(id, 2, 1, 8000)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.history[0].revision").value(3))
            .andExpect(jsonPath("$.data.history[0].templateRevision").value(1));
    }

    @Test
    void untrustedTemplateImportsCannotGrantApprovalOrTransferAnAiProvider() throws Exception {
        for (String policy : List.of("{\"invalid\":true}",
            "{\"ai\":true,\"aiProvider\":\"not-allowed\"}")) {
            mvc.perform(post(TEMPLATES)
                    .with(user("admin").roles("ADMIN"))
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"import\",\"revision\":0,\"policy\":" +
                            policy +
                            "}")).andExpect(status().isBadRequest());
        }
        mvc.perform(post(TEMPLATES)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"import\",\"revision\":0,\"policy\":{},\"approvedBy\":\"fake\"}")).andExpect(status().isBadRequest());
    }
}

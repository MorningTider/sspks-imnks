package com.morningtider.spk.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.platform.component.DependencyVerifications;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.vo.DependencyVerificationVo.Claim;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

/** 核对依赖源选择、策略修订、旧 Worker 及独立校验限制。 */
@SpringBootTest(properties = {
        "platform.admin-password=dependency-routes-test",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "SPK_APPROVED_PROXIES=relay=http://proxy.example:8080",
        "SPK_DEPENDENCY_REPOSITORIES=[{\"id\":\"private\",\"ecosystem\":\"npm\",\"kind\":\"PRIVATE\",\"base\":\"https://private.example/team\",\"credential\":true},{\"id\":\"conflict\",\"ecosystem\":\"maven-check\",\"kind\":\"PRIVATE\",\"base\":\"https://repo.maven.apache.org/central\",\"credential\":false}]",
    })
@AutoConfigureMockMvc
@WithMockUser(roles = "ADMIN")
@Transactional
class DependencySourcesApiTest {

    private static final String API =
        "/api/admin/platform/settings/dependency-sources";

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private DependencySourcesService policies;

    @Test
    void dependencyCheckRejectsUnknownRoutesWithoutSavingOrConnecting() throws Exception {
        String catalog = policies.read().catalog();
        for (String endpoint : List.of("/check", "/verify", "/verifications")) {
            for (String source : List.of("go-cn",
                "missing",
                "https://example.invalid")) {
                mvc.perform(post(API + endpoint)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(new Probe(catalog, "npm", source, "@direct")))).andExpect(status().isBadRequest());
            }
            mvc.perform(post(API + endpoint)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(new Probe("old", "npm", "@official", "@direct")))).andExpect(status().isConflict());
        }
        byte[] body = mvc
            .perform(post(API + "/verify")
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(new Probe(catalog, "npm", "private", "@direct"))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        assertTrue(mapper.readTree(body).at("/data/result").asText().contains("Worker"));
        assertNull(policies.snapshot());
    }

    @Test
    void nugetFilesAndMetadataRemainSeparateOnTheSameProxy() {
        String summary = """
        [dependency-summary] [{"origin":"api.nuget.org","source":"@official","proxy":"relay","requests":2,"successes":1,"transient":1,"bytes":123,"elapsedMillis":345,"cooling":true,"ecosystem":"nuget"},
        {"origin":"api.nuget.org","source":"@official","proxy":"relay","requests":1,"successes":1,"transient":0,"bytes":250,"elapsedMillis":999,"cooling":false,"ecosystem":"nuget-files"}]
        """;
        policies.recordTransfers("task",
            "bad",
            summary.replace("nuget-files", "npm"));
        policies.recordTransfers("task",
            "wrong",
            summary.replace("api.nuget.org", "registry.npmjs.org"));
        assertTrue(policies.read().activity().isEmpty());
        jdbc.update("INSERT INTO spk_build_attempt_logs(task_id,attempt_id,output) VALUES('task','valid','log')");
        jdbc.update("""
            INSERT INTO spk_build_tasks (id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at)
            VALUES('task','project','repo','GIT','main','sha','image','FAILED','2026-01-01T00:00:00Z')
            """);
        jdbc.update("INSERT INTO spk_build_attempt_claims(attempt_id,task_id,claimed_at,queue_millis) VALUES ('valid','task',10,0)");
        jdbc.update("INSERT INTO spk_attempt_policy(attempt_id,worker_name,policy_revision,build_seconds,hard_until,git_policy) VALUES ('valid','sample-worker',1,60,120,'{}')");
        policies.recordTransfers("task", "valid", summary);
        assertEquals("sample-worker",
            policies.read().activity().getFirst().workerName());
        assertEquals("nuget",
            policies
                .read()
                .activity()
                .getFirst()
                .transfers()
                .getFirst()
                .ecosystem());
        assertEquals("nuget-files",
            policies
                .read()
                .activity()
                .getFirst()
                .transfers()
                .getLast()
                .ecosystem());
    }

    @Test
    void downloadSummariesAreBoundedAndBelongToTheirAttempt() throws Exception {
        String summary = """
        [dependency-summary] [{"origin":"registry.npmjs.org","source":"private","proxy":"relay","requests":2,"successes":1,"transient":1,"bytes":123,"elapsedMillis":345,"cooling":false}]
        """;
        for (String invalid : List.of("plain text",
            summary.substring(0, 34),
            summary.replace("private", "missing"),
            summary.replace("relay", "unapproved"),
            summary.replace("registry.npmjs.org", "pypi.org"),
            summary.replace("123", "-1"),
            summary.replace("123", "null"),
            summary.replace("345", "15.2"),
            summary.replace("private", "https://example.invalid"))) {
            policies.recordTransfers("task", "bad", invalid);
        }
        assertTrue(policies.read().activity().isEmpty());
        for (int index = 0; index < 51; index++) {
            String attempt = "a" + index;
            jdbc.update("INSERT INTO spk_build_attempt_logs(task_id,attempt_id,output) VALUES('task',?,'log')",
                attempt);
            policies.recordTransfers("task",
                attempt,
                summary.replace("123", Integer.toString(index)));
            policies.recordTransfers("task", attempt, summary);
        }
        byte[] response = mvc
            .perform(get(API))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        JsonNode activity = mapper
            .readTree(response)
            .path("data")
            .path("activity");
        assertEquals(50, activity.size());
        assertEquals(50,
            activity.get(0).path("transfers").get(0).path("bytes").asInt());
        assertEquals(1,
            activity.get(0).path("transfers").get(0).path("transient").asInt());
        assertEquals(1,
            activity.get(49).path("transfers").get(0).path("bytes").asInt());
        assertEquals(50,
            jdbc.queryForObject("SELECT count(*) FROM spk_dependency_activity",
                Integer.class));
        tasks.deleteLogs("task");
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_dependency_activity",
                Integer.class));
        assertTrue(policies.read().activity().isEmpty());
    }

    private record Probe(String catalog,
        String ecosystem,
        String source,
        String proxy) {}

    private ResultActions save(DependencySources input) throws Exception {
        return mvc.perform(put(API)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(input)));
    }

    @Test
    void platformMetadataDoesNotChangeWorkerRoutes() throws Exception {
        String catalog = policies.read().catalog();
        Group queries = new Group("tool-npm",
            List.of(new Route("tool-npm-cn", "relay"),
                new Route("@official", "@inherit")));
        save(new DependencySources(0, catalog, List.of(queries))).andExpect(status().isOk());
        assertTrue(policies.compatible(null));
        assertNull(policies.snapshot());
        List<com.morningtider.spk.platform.dto.ToolMetadata.Endpoint> paths =
            policies.metadata("pnpm", "direct", java.net.Proxy.NO_PROXY);
        assertEquals("https://registry.npmmirror.com", paths.getFirst().base());
        assertEquals("proxy:relay", paths.getFirst().route());
        assertEquals(java.net.Proxy.NO_PROXY, paths.getLast().proxy());
        assertTrue(policies.metadata("go", "direct", java.net.Proxy.NO_PROXY).isEmpty());
        Group downloads = new Group("npm",
            List.of(new Route("npm-cn", "@inherit")));
        save(new DependencySources(1, catalog, List.of(queries, downloads))).andExpect(status().isOk());
        assertEquals(List.of(downloads), policies.snapshot().groups());
    }

    @Test
    void explicitRoutesFrozenForLeaseAndResetToInherited() throws Exception {
        byte[] response = mvc
            .perform(get(API))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        String catalog = mapper
            .readTree(response)
            .path("data")
            .path("catalog")
            .asText();
        assertTrue(catalog.matches("[a-f0-9]{64}"));
        assertTrue(policies.compatible(null));
        assertNull(policies.snapshot());
        List<Group> groups = List.of(new Group("npm",
                List.of(new Route("private", "relay"),
                    new Route("npm-cn", "@direct"),
                    new Route("@official", "@inherit"))));
        DependencySources policy = new DependencySources(0, catalog, groups);
        save(policy).andExpect(status().isOk());
        assertFalse(policies.compatible(null));
        assertTrue(policies.compatible(catalog));
        DependencySources lease = policies.snapshot();
        assertEquals(groups, lease.groups());
        assertEquals(1, lease.revision());
        assertFalse(mapper.writeValueAsString(lease).contains(".example"));
        save(policy).andExpect(status().isConflict());
        save(new DependencySources(1, "changed", List.of())).andExpect(status().isConflict());
        save(new DependencySources(1, catalog, List.of())).andExpect(status().isOk());
        assertNull(policies.snapshot());
        assertEquals(groups, lease.groups());
    }

    @Test
    void unauthorizedRoutesAndSharedMavenCheckHostRejected() throws Exception {
        String catalog = policies.read().catalog();
        Route official = new Route("@official", "@inherit");
        for (Group group : List.of(new Group("npm",
                List.of(new Route("https://free.example", "@direct"))),
            new Group("npm", List.of(new Route("go-cn", "relay"))),
            new Group("pypi", List.of(new Route("@official", "unapproved"))),
            new Group("npm", List.of(official, official)),
            new Group("maven-check", List.of(new Route("conflict", "@inherit"))))) {
            save(new DependencySources(0, catalog, List.of(group))).andExpect(status().isBadRequest());
        }
        assertNull(policies.snapshot());
    }

    @Test
    void unrelatedPresetsRemainClaimableWithOldWorker() {
        for (String id : List.of("auto", "preset")) {
            jdbc.update("""
                INSERT INTO spk_build_pipeline_revisions
                  (id, project_id, template, image, work_directory, artifact_path, package_info, service_script, schema_version)
                VALUES (?, 'fixture', 'shell', 'image', '.', 'output', '', '', 17)
                """,
                id);
            jdbc.update("""
                INSERT INTO spk_build_pipeline_stages
                  (revision_id, position, name, image, work_directory, command, artifact_path)
                VALUES (?, 0, 'compile', 'image', '.', 'build', 'out')
                """,
                id);
            jdbc.update("INSERT INTO spk_build_stage_toolchains (revision_id, position, template, toolchain_lock) VALUES (?,0,?,'{}')",
                id,
                "auto".equals(id) ? "npm" : "preset:custom:builder");
            jdbc.update("""
                INSERT INTO spk_build_tasks
                  (id, project_id, repository, source, ref_name, commit_sha, image, state, queued_at, pipeline_revision_id)
                VALUES (?, 'fixture', 'repo', 'GIT', 'main', 'commit', 'image', 'QUEUED', '2026-01-01T00:00:00Z', ?)
                """,
                id,
                id);
        }
        assertEquals(List.of("preset"), candidates(false));
        assertEquals(List.of("auto", "preset"), candidates(true));
    }

    private List<String> candidates(boolean enabled) {
        return tasks
            .selectCandidates(true,
                true,
                17,
                true,
                true,
                true,
                true,
                true,
                true,
                "linux/amd64",
                enabled,
                false,
                Set.of(),
                5,
                0)
            .stream()
            .map(BuildTaskDo::getId)
            .toList();
    }

    private JsonNode readTimeout(String ecosystem) throws Exception {
        return mapper
            .readTree(mvc
                    .perform(get(API + "/timeouts/" + ecosystem))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private ResultActions timeout(String ecosystem,
        String fields) throws Exception {
        return mvc.perform(put(API + "/timeouts/" + ecosystem)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(fields));
    }

    @Test
    void timeoutEditsAreIndependentOfRoutesAndOtherEcosystems() throws Exception {
        JsonNode defaults = readTimeout("composer");
        assertEquals(0, defaults.path("revision").asInt(-1));
        assertEquals(4, defaults.path("connectSeconds").asInt());
        assertEquals(15, defaults.path("fileSeconds").asInt());
        String save = """
        {"revision":0,"connectSeconds":10,"fileSeconds":240}
        """;
        timeout("composer", save).andExpect(status().isOk());
        timeout("composer", save).andExpect(status().isConflict());
        assertEquals(240, readTimeout("composer").path("fileSeconds").asInt());
        assertEquals(1, policies.timeout("composer").revision());
        assertEquals(defaults, readTimeout("tool-composer"));
        assertEquals(defaults, readTimeout("nuget"));
        for (String invalid : List.of(save.replace("240", "301"),
            save.replace("240", "5"),
            save.replace("240", "0"),
            save.replace("10", "0"),
            save.replace("10", "31"),
            save.replace("240", "36.2"),
            save.replace("10", "null"),
            save.replace("240", "null"),
            save.replace("0,\"connect", "-1,\"connect"))) {
            timeout("nuget", invalid).andExpect(status().isBadRequest());
        }
        timeout("unknown", save).andExpect(status().isBadRequest());
        timeout("composer",
            save.replace("0,\"connect", "1,\"connect").replace("240", "300")).andExpect(status().isOk());
        assertEquals(2, policies.timeout("composer").revision());
        assertEquals(300, policies.timeout("composer").fileSeconds());
        assertEquals(defaults, readTimeout("nuget"));
        assertEquals(0, policies.read().revision());
        assertNull(policies.snapshot());
    }

    @Resource
    private DependencyVerifications checks;

    @Test
    void workerProbeIsScopedToActorWorkerLeaseAndCurrentConfiguration() throws Exception {
        String catalog = policies.read().catalog();
        String path = API + "/verifications";
        String claim = "/api/worker/builds/dependency-probes/claim";
        RequestPostProcessor worker = user("test-worker").roles("WORKER");
        mvc.perform(post(claim).with(worker).with(csrf())).andExpect(status().isOk());
        assertTrue(checks.recent("one").workers().contains("test-worker"));
        byte[] request = mapper.writeValueAsBytes(new Probe(catalog, "npm", "private", "@direct"));
        String id = mapper
            .readTree(mvc
                    .perform(post(path + "/workers/test-worker")
                            .with(csrf())
                            .with(user("one").roles("ADMIN"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(request))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .at("/data/id")
            .asText();
        assertEquals(id,
            checks
                .start("one",
                    catalog,
                    "npm",
                    new Route("private", "@direct"),
                    "test-worker")
                .id());
        assertTrue(checks.recent("one").jobs().getFirst().waiting());
        assertTrue(checks.recent("two").jobs().isEmpty());
        assertNull(checks.claim("second-worker"));
        Claim lease = checks.claim("test-worker");
        assertEquals(id, lease.id());
        assertEquals("private",
            lease
                .dependencySources()
                .groups()
                .getFirst()
                .routes()
                .getFirst()
                .source());
        assertFalse(mapper.writeValueAsString(lease).contains("private.example"));
        assertNull(checks.claim("test-worker"));
        String finish =
            "/api/worker/builds/dependency-probes/" + id + "/finish";
        mvc.perform(post(finish)
                .with(user("second-worker").roles("WORKER"))
                .with(csrf())
                .param("leaseId", lease.leaseId())
                .param("outcome", "MISSING")
                .param("bytes", "0")
                .param("elapsedMillis", "15")).andExpect(status().isNotFound());
        mvc.perform(post(finish)
                .with(worker)
                .with(csrf())
                .param("leaseId", lease.leaseId())
                .param("outcome", "VERIFIED")
                .param("proxy", "@direct")
                .param("digest", "0".repeat(64))
                .param("bytes", "10")
                .param("elapsedMillis", "15")).andExpect(status().isBadRequest());
        mvc.perform(post(finish)
                .with(worker)
                .with(csrf())
                .param("leaseId", lease.leaseId())
                .param("outcome", "ACCESS")
                .param("bytes", "0")
                .param("elapsedMillis", "15")).andExpect(status().isOk());
        mvc.perform(post(finish)
                .with(worker)
                .with(csrf())
                .param("leaseId", lease.leaseId())
                .param("outcome", "ACCESS")
                .param("bytes", "0")
                .param("elapsedMillis", "15")).andExpect(status().isNotFound());
        JsonNode history = mapper.readTree(mvc
                .perform(get(path).with(user("one").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray());
        assertEquals(id, history.at("/data/jobs/0/id").asText());
        assertFalse(history.at("/data/jobs/0/report/ok").asBoolean(true));
        assertFalse(history.toString().contains(lease.leaseId()));
        policies.saveTimeout("npm", new DependencyTimeout(0, 5, 30), "admin");
        assertTrue(checks.recent("one").jobs().isEmpty());
        mvc.perform(get(path + "/" + id).with(user("one").roles("ADMIN"))).andExpect(status().isConflict());
        checks.start("one",
            catalog,
            "npm",
            new Route("@official", "@direct"),
            "test-worker");
        policies.save(new DependencySources(0, catalog, List.of()), "admin");
        assertNull(checks.claim("test-worker"));
        assertTrue(checks.recent("one").jobs().isEmpty());
    }

    @Test
    void backgroundProbeIsIsolatedByActorAndNeverUsesPrivateCredentials() throws Exception {
        String catalog = policies.read().catalog();
        String start = API + "/verifications";
        byte[] body = mvc
            .perform(post(start)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(new Probe(catalog, "npm", "private", "relay"))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
        String statusUrl =
            start + "/" + mapper.readTree(body).at("/data/id").asText();
        mvc.perform(get(statusUrl).with(user("other-admin").roles("ADMIN"))).andExpect(status().isNotFound());
        mvc.perform(get(start + "/unknown")).andExpect(status().isNotFound());
        for (int i = 0; i < 50; i++) {
            JsonNode result = mapper
                .readTree(mvc
                        .perform(get(statusUrl))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray())
                .at("/data/report");
            if (result.isObject()) {
                assertFalse(result.path("ok").asBoolean(true));
                assertTrue(result.path("result").asText().contains("Worker"));
                assertFalse(result.toString().contains("private.example"));
                return;
            }
            Thread.sleep(20);
        }
        fail("No verification result");
    }
}

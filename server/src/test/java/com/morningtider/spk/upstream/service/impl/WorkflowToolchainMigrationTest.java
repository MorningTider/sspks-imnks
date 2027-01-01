package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildProgressDto;
import com.morningtider.spk.build.dto.BuildRecoveryDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.impl.WorkflowQueueing.EnqueuedRun;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.List;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/** 使用真实审批、流程和 SQLite 队列，不执行实际构建或发布。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-migration-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@Transactional
class WorkflowToolchainMigrationTest {

    private static final String PATH =
        "/api/admin/upstream/projects/p/workflow/toolchain-migration";
    private static final String IMAGE = "sha256:" + "a".repeat(64);

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSession sql;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private UpstreamWorkflowMapper mapper;

    @Resource
    private WorkflowQueueing queue;

    @Resource
    private BuildTaskService builds;

    @Resource
    private BuildEnvironmentService environments;

    @Resource
    private DependencySourcesService sources;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private MockMvc mvc;

    @MockitoBean
    private GithubUpstreamVersionService versions;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("SPK_NETWORK_CATALOG_DIR", () ->
            storage.resolve("private").toString());
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @BeforeEach
    void project() {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch,deployment_policy)
            VALUES('p','Repository','https://github.com/team/repo','BRANCH','main','main','CONTAINER_ALLOWED')
            """);
    }

    private String recipe(boolean buildkit,
        boolean pinned,
        String command,
        String image,
        boolean approve) {
        return recipe(buildkit, pinned, command, image, approve, 300, null);
    }

    private String recipe(boolean buildkit,
        boolean pinned,
        String command,
        String image,
        boolean approve,
        Integer timeout,
        String dependencyInput) {
        String template = buildkit ? "buildkit" : "script";
        String lock = buildkit
            ? "linux/amd64;bash=5.2.0;docker=27.1.2;buildx=0.17.0"
            : "linux/amd64;bash=5.2.0";
        BuildPipelineStageDto stage = new BuildPipelineStageDto("compile",
            image,
            ".",
            command,
            "dist",
            buildkit ? "buildkit-shell" : "shell",
            "app",
            List.of(),
            null,
            dependencyInput,
            timeout,
            null,
            null,
            null,
            null,
            null,
            pinned ? template : null,
            pinned ? lock : null);
        BuildPipelineDto draft = new BuildPipelineDto(null,
            "p",
            "application",
            image,
            ".",
            "dist",
            "",
            "",
            null,
            null,
            null,
            null,
            null,
            "app",
            null,
            List.of(stage),
            null,
            null,
            null);
        BuildPipelineDto saved = pipelines.create("p", draft);
        if (approve) pipelines.approve("p", saved.id(), "tester");
        return saved.id();
    }

    private String recipe(boolean buildkit, boolean pinned) {
        return recipe(buildkit, pinned, "echo compile", IMAGE, true);
    }

    @ParameterizedTest
    @ValueSource(ints = { 14, 16, 19, 20 })
    void buildkitRequiresGitButAcceptsDependencyArchives(int schema) throws Exception {
        String id = recipe(schema != 19,
            schema >= 19,
            "echo compile",
            IMAGE,
            true,
            schema == 14 ? null : 300,
            "deps");
        assertEquals(schema, pipelines.list("p").getFirst().schemaVersion());
        String graph = """
        {"steps":[
          {"id":"source","kind":"DETECT","after":[]},
          {"id":"fixed","kind":"PREPARE_SOURCE","after":["source"],"values":{"inputs":[
            {"name":"repository","type":"STRING","binding":{"stepId":"source","output":"repository"}},
            {"name":"commit","type":"STRING","binding":{"stepId":"source","output":"commit"}}]}},
          {"id":"cache","kind":"PREPARE_NPM","after":["source"],"values":{"inputs":[
            {"name":"repository","type":"STRING","binding":{"stepId":"source","output":"repository"}},
            {"name":"commit","type":"STRING","binding":{"stepId":"source","output":"commit"}},
            {"name":"path","type":"STRING","literal":"package-lock.json"}]}},
          {"id":"app","kind":"BUILD_APPLICATION","after":["source","cache","fixed"],"value":"%s","values":{"inputs":[
            {"name":"deps","type":"ARCHIVE","binding":{"stepId":"cache","output":"archive"}}%s]}}
        ]}
        """;
        String source = """
        ,{"name":"sourceArchive","type":"SOURCE_ARCHIVE","binding":{"stepId":"fixed","output":"archive"}}
        """;
        ObjectMapper json = new ObjectMapper();
        workflow.previewDraft("p",
            json.readValue(graph.formatted(id, ""), UpstreamWorkflowDto.class));
        UpstreamWorkflowDto withSource = json.readValue(graph.formatted(id, source),
            UpstreamWorkflowDto.class);
        if (schema == 19) {
            workflow.previewDraft("p", withSource);
        } else {
            assertThrows(UpstreamException.class, () ->
                workflow.previewDraft("p", withSource));
        }
    }

    private UpstreamWorkflowDto bind(String recipe) {
        return workflow.save("p",
            new UpstreamWorkflowDto(true,
                null,
                List.of(new Step(Kind.DETECT, ""),
                    new Step(Kind.BUILD_APPLICATION, recipe)),
                180,
                null,
                List.of(),
                false),
            "admin");
    }

    private EnqueuedRun enqueue(String sha, String trigger) {
        UpstreamCheckDto check = new UpstreamCheckDto(new UpstreamCandidateDto("BRANCH", "main", sha.repeat(40)),
            "CHANGED",
            "2026-02-01T00:00:00Z",
            "https://github.com/team/repo",
            null);
        return queue.enqueueRun(mapper.selectById("p"),
            check,
            null,
            null,
            trigger);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void preservesScheduleAndHistoryAcrossMigrationAndRollback(boolean buildkit) {
        String original = recipe(buildkit, false);
        String locked = recipe(buildkit, true);
        UpstreamWorkflowDto prior = bind(original);
        String failed = enqueue("a", "CRON").run().getId();
        String succeeded = enqueue("b", "CRON").run().getId();
        db.update("UPDATE upstream_workflow_runs SET state='FAILED' WHERE id=?",
            failed);
        db.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE id=?",
            succeeded);
        UpstreamWorkflowDto migrated = workflow.migrateToolchain("p",
            prior.revision(),
            original,
            locked,
            "admin");
        assertNotEquals(prior.revision(), migrated.revision());
        assertEquals(locked, migrated.steps().getLast().value());
        assertTrue(migrated.scheduled());
        assertEquals(180, migrated.intervalMinutes());
        assertEquals(prior.entries(), migrated.entries());
        assertEquals(prior.tagOnly(), migrated.tagOnly());
        assertEquals(2,
            db.queryForObject("SELECT count(*) FROM upstream_workflow_runs",
                Integer.class));
        assertEquals(failed, enqueue("a", "CRON").run().getId());
        assertEquals(succeeded, enqueue("b", "CRON").run().getId());
        EnqueuedRun next = enqueue("c", "CRON");
        assertTrue(next.created());
        assertEquals(migrated.revision(), next.run().getRevision());
        assertTrue(next.run().getStepsJson().contains(locked));
        assertTrue(enqueue("a", "MANUAL").created());
        UpstreamWorkflowDto rolledBack = workflow.migrateToolchain("p",
            migrated.revision(),
            locked,
            original,
            "admin");
        assertEquals(prior.steps(), rolledBack.steps());
        assertFalse(enqueue("b", "CRON").created());
        assertFalse(enqueue("c", "CRON").created());
        workflow.migrateToolchain("p",
            rolledBack.revision(),
            original,
            locked,
            "admin");
        assertFalse(enqueue("b", "CRON").created());
        assertTrue(enqueue("d", "CRON").created());
    }

    private BuildClaimDto claimBuild() {
        return builds.claim(true,
            true,
            20,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            "recovery-worker",
            "linux/amd64");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "# sspks-cache=project\n" })
    void wheelInputRequiresNewWorkerAndOnlySharesPythonRoutes(String prefix) {
        String command =
            prefix +
            "# spk:python-wheels 3.12 demo==1.0 helper==2.0\necho build";
        bind(recipe(true, true, command, IMAGE, true));
        enqueue("a", "CRON");
        workflow.executeNext();
        workflow.executeNext();
        String catalog = sources.read().catalog();
        Group index = new Group("pypi",
            List.of(new Route("@official", "@inherit")));
        Group files = new Group("python",
            List.of(new Route("pypi-files-cn", "@inherit")));
        Group unrelated = new Group("npm",
            List.of(new Route("npm-cn", "@inherit")));
        sources.save(new DependencySources(0, catalog, List.of(index, files, unrelated)),
            "admin");
        assertNull(claimWheels(catalog, false));
        assertNull(claimWheels("wrong", true));
        String managed = null;
        if (!prefix.isEmpty()) {
            managed = sources.saveCatalog(sources.catalog(), "admin").catalog();
            assertNull(claimWheels(catalog, true));
            assertNull(claimWheels(catalog, true, true, false));
        }
        BuildClaimDto claim = claimWheels(catalog, true, managed != null);
        assertEquals(managed, claim.dependencySources().managedCatalog());
        assertEquals(command, claim.pipeline().stages().getFirst().command());
        assertEquals(List.of(index, files), claim.dependencySources().groups());
        assertEquals(catalog, claim.dependencySources().catalog());
    }

    private BuildClaimDto claimWheels(String catalog, boolean wheels) {
        return claimWheels(catalog, wheels, false);
    }

    private MockHttpServletRequestBuilder pnpmWorker(String catalog) {
        return post("/api/worker/builds/claim")
            .with(user("package-worker").roles("WORKER"))
            .with(csrf())
            .param("platformPipeline", "true")
            .param("spkVersionOverride", "true")
            .param("pipelineSchemaVersion", "20")
            .param("upgradeHooks", "true")
            .param("httpsGit", "true")
            .param("heartbeat", "true")
            .param("dependencySourcesSha256", catalog)
            .param("dependencyCatalog", "true")
            .param("dependencyCatalogV2", "true");
    }

    private void authorizeBuildkit() {
        environments.save("p",
            new BuildEnvironmentPlan(0,
                true,
                IMAGE,
                List.of("sha256:" + "d".repeat(64)),
                true),
            "admin");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void buildkitPnpmRequiresTheAuthorizedCatalogAndKeepsWheelInputs(boolean wheels) throws Exception {
        authorizeBuildkit();
        String command = wheels
            ? "# spk:python-wheels 3.12 demo==1.0\necho compile"
            : "echo compile";
        String revision = recipe(true, true, command, IMAGE, true);
        bind(revision);
        enqueue("a", "CRON");
        workflow.executeNext();
        workflow.executeNext();
        String catalog = sources.read().catalog();
        Group npm = new Group("npm",
            List.of(new Route("npm-cn", "@direct"),
                new Route("@official", "@inherit")));
        Group index = new Group("pypi",
            List.of(new Route("@official", "@inherit")));
        Group files = new Group("python",
            List.of(new Route("pypi-files-cn", "@inherit")));
        Group unrelated = new Group("go",
            List.of(new Route("@official", "@inherit")));
        sources.save(new DependencySources(0,
                catalog,
                List.of(npm, index, files, unrelated)),
            "admin");
        String managed = sources
            .saveCatalog(sources.catalog(), "admin")
            .catalog();
        mvc.perform(pnpmWorker("outdated")
                .param("buildkitPnpmRevisions", "other," + revision)
                .param("pythonWheels", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(pnpmWorker(catalog)
                .param("buildkitPnpmRevisions", "other," + revision)
                .param("pythonWheels", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.dependencySources.catalog").value(catalog))
            .andExpect(jsonPath("$.data.dependencySources.managedCatalog").value(managed))
            .andExpect(jsonPath("$.data.dependencySources.groups.length()").value(wheels ? 3 : 1))
            .andExpect(jsonPath("$.data.dependencySources.groups[0].ecosystem").value("npm"))
            .andExpect(jsonPath("$.data.dependencySources.groups[0].routes[0].source").value("npm-cn"))
            .andExpect(jsonPath("$.data.dependencySources.groups[0].routes[1].source").value("@official"))
            .andExpect(jsonPath("$.data.pipeline.stages[0].command").value(command));
    }

    @ParameterizedTest
    @CsvSource({ "true,true,npm", "false,false,npm", "false,true,go" })
    void pnpmNeedsAllOfWorkerOptInProjectApprovalAndNpmGroup(boolean older,
        boolean approved,
        String ecosystem) throws Exception {
        if (approved) authorizeBuildkit();
        String revision = recipe(true, true);
        bind(revision);
        enqueue("a", "CRON");
        workflow.executeNext();
        workflow.executeNext();
        Group group = new Group(ecosystem,
            List.of(new Route("@official", "@direct")));
        sources.save(new DependencySources(0, sources.read().catalog(), List.of(group)),
            "admin");
        MockHttpServletRequestBuilder request = pnpmWorker("outdated");
        if (!older) request.param("buildkitPnpmRevisions", revision);
        mvc.perform(request)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").exists())
            .andExpect(jsonPath("$.data.dependencySources").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void otherApprovedRevisionStillRunsWithoutNpmEvenIfCatalogIsOutdated(boolean outdated) throws Exception {
        authorizeBuildkit();
        String revision = recipe(true, true);
        bind(revision);
        enqueue("a", "CRON");
        workflow.executeNext();
        workflow.executeNext();
        String catalog = sources.read().catalog();
        Group group = new Group("npm", List.of(new Route("npm-cn", "@direct")));
        sources.save(new DependencySources(0, catalog, List.of(group)),
            "admin");
        mvc.perform(pnpmWorker(outdated ? "outdated" : catalog).param("buildkitPnpmRevisions",
                "other," + revision + "-other"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.pipeline.id").value(revision))
            .andExpect(jsonPath("$.data.dependencySources").doesNotExist());
    }

    private BuildClaimDto claimWheels(String catalog,
        boolean wheels,
        boolean managed) {
        return claimWheels(catalog, wheels, managed, managed);
    }

    private BuildClaimDto claimWheels(String catalog,
        boolean wheels,
        boolean managed,
        boolean completeCatalog) {
        return builds.claim(true,
            true,
            20,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            "wheel-worker",
            "linux/amd64",
            catalog,
            wheels,
            managed,
            completeCatalog,
            "");
    }

    private BuildClaimDto startApplication() {
        bind(recipe(false, true));
        enqueue("a", "CRON");
        workflow.executeNext();
        workflow.executeNext();
        return claimBuild();
    }

    @ParameterizedTest
    @CsvSource({
        "No matching distribution found for private-name, pip 未找到兼容的依赖版本",
        "bind source path does not exist /private-name, Docker 挂载失败",
        "unknown option --mtime private-name, Git 不支持归档参数",
        "unknown command private-name, 命令执行失败",
    })
    void explainsNewAndHistoricalBuildFailuresWithoutExposingLogs(String line,
        String expected) throws Exception {
        BuildClaimDto claim = startApplication();
        String build = claim.task().id();
        String logs = """
        {"fetch-source":"authentication failed: private-name", "custom-stage-1":"%s"}
        """.formatted(line);
        builds.finish(build,
            claim.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
            null,
            null,
            new MockMultipartFile("buildLog",
                "build-stage-logs.json",
                "application/json",
                logs.getBytes()),
            null,
            null);
        BuildProgressDto progress = builds.progress(build);
        assertTrue(progress.failureReason().contains(expected),
            progress.failureReason());
        assertEquals("NOT_CONFIGURED",
            progress.projectTests().current().status());
        assertFalse(progress.failureReason().contains("private-name"));
        UpstreamWorkflowDto.Run run = workflow.recent("p").getFirst();
        String id = run.id();
        String node = run.nodes().getLast().id();
        db.update("UPDATE upstream_workflow_runs SET available_at=0 WHERE id=?",
            id);
        db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json,?,0) WHERE run_id=?",
            "$." + node + ".readyAt",
            id);
        workflow.executeNext();
        String reason = "构建失败 · " + progress.failureReason();
        UpstreamWorkflowDto.Run failure = workflow.recent("p").getFirst();
        assertEquals(reason, failure.nodes().getLast().message());
        assertEquals(reason, failure.outcome().reason());
        assertFalse(reason.contains("项目测试"));
        assertEquals(reason,
            workflow
                .history("p", null, null, null, null, 1, 10)
                .items()
                .getFirst()
                .message());

        String old = "构建失败 · custom-stage-1 项目测试未配置。";
        db.update("UPDATE upstream_workflow_runs SET message=? WHERE id=?",
            old,
            id);
        db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json,?,?) WHERE run_id=?",
            "$." + node + ".message",
            old,
            id);
        sql.clearCache();
        UpstreamWorkflowDto.Run historical = workflow.recent("p").getFirst();
        assertEquals(reason, historical.message());
        assertEquals(reason, historical.nodes().getLast().message());
        assertEquals(reason, historical.outcome().reason());
        db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json,?,1) WHERE run_id=?",
            "$." + node + ".completedAt",
            id);
        sql.clearCache();
        UpstreamWorkflowDto.Run stale = workflow.recent("p").getFirst();
        assertEquals(1L, stale.nodes().getLast().completedAt());
        assertTrue(stale.message().contains("命令执行失败"), stale.message());
        builds.retry(build);
        BuildClaimDto retry = claimBuild();
        builds.finish(build,
            retry.leaseId(),
            null,
            "custom-stage-1",
            List.of("claimed:0", "fetch-source:1", "custom-stage-1:2"),
            null,
            null,
            null,
            null,
            null);
        assertTrue(builds.progress(build).failureReason().contains("命令执行失败"));
        BuildRecoveryDto refusal = builds.recovery(builds.progress(build).task());
        assertTrue(refusal.message().contains("不自动补试"));
        assertTrue(refusal.earliestAt() == null && refusal.used() == null);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "source-transient",
            "docker-transient",
            "dependency-transient",
        })
    void neverAcceptsRetryableFailuresAfterACommandOrWithoutEvidence(String stage) throws Exception {
        BuildClaimDto claim = startApplication();
        String id = claim.task().id();
        for (List<String> trace : List.of(List.of("claimed:0", "custom-stage-1:2", stage + ":3"),
            List.of("claimed:0", stage + ":2", "custom-stage-1:3"),
            List.of("claimed:0", "fetch-source:1"))) {
            String failure = trace
                .getLast()
                .split(":")[0]
                .equals("custom-stage-1")
                ? "custom-stage-1"
                : stage;
            BuildException invalid = assertThrows(BuildException.class, () ->
                builds.finish(id,
                    claim.leaseId(),
                    null,
                    failure,
                    trace,
                    null,
                    null,
                    null,
                    null,
                    null));
            assertEquals(BuildErrorCode.BUILD_PHASE_TRACE_INVALID.getCode(),
                invalid.getErrorCode());
        }
        if ("source-transient".equals(stage)) {
            assertEquals("fetch-source",
                builds
                    .finish(id,
                        claim.leaseId(),
                        null,
                        stage,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null)
                    .failureStage());
        } else {
            assertThrows(BuildException.class, () ->
                builds.finish(id,
                    claim.leaseId(),
                    null,
                    stage,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "source-integrity",
            "source-archive",
            "resource-exhausted",
            "dependency-auth",
            "dependency-missing",
            "dependency-integrity",
            "docker-mount",
        })
    void acceptsNewPermanentFailureDiagnostics(String stage) throws Exception {
        BuildClaimDto claim = startApplication();
        String id = claim.task().id();
        builds.finish(id,
            claim.leaseId(),
            null,
            stage,
            List.of("claimed:0", stage + ":2"),
            null,
            null,
            null,
            null,
            null);
        BuildProgressDto observed = builds.progress(id);
        assertEquals(stage, observed.task().failureStage());
        assertFalse(observed.failureReason().contains("无法识别"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "MANUAL",
            "CRON",
            "EVENT",
            "EVENT_RELEASE",
            "LEGACY",
            "WORKER_OFFLINE",
            "RESOURCE_LOW",
        })
    void scheduleRecoversTheSamePinnedBuildOnlyWithinItsOwnBudget(String trigger) throws Exception {
        boolean event = trigger.startsWith("EVENT");
        boolean branch = trigger.equals("EVENT") || trigger.equals("LEGACY");
        String repository = "https://github.com/team/repo";
        String kind = branch ? "BRANCH" : "RELEASE";
        String ref = branch ? "main" : "v1.2.3";
        if (!branch) db.update("UPDATE upstream_projects SET source='RELEASE',ref_name='' WHERE id='p'");
        if (event) {
            workflow.save("p",
                new ObjectMapper().readValue("""
                    {"scheduled":true,"tagOnly":false,"steps":[{"id":"script","kind":"SCRIPT","after":[],
                     "script":{"image":"%s","workDirectory":".","command":"true"}}]}
                    """.formatted(IMAGE),
                    UpstreamWorkflowDto.class),
                "admin");
        } else {
            bind(recipe(false, true));
            db.update("INSERT OR IGNORE INTO upstream_workflow_tag_only(project_id) VALUES ('p')");
        }
        when(versions.preview(repository, kind, branch ? "main" : "", "main")).thenReturn(new UpstreamCandidateDto(kind, ref, "a".repeat(40)));
        long tick = System.currentTimeMillis();
        if (trigger.equals("LEGACY")) {
            enqueue("a", "CRON");
            db.update("UPDATE upstream_workflow_runs SET created_at=1 WHERE project_id='p'");
        } else if (trigger.equals("CRON")) {
            assertTrue(workflow.checkPlatformSchedule("p", tick++));
        } else {
            workflow.start("p");
        }
        UpstreamWorkflowDto.Run run = workflow.recent("p").getFirst();
        String id = run.id();
        String step = run.nodes().getLast().id();
        if (!event) workflow.executeNext();
        String build = null;
        for (int attempt = 1; attempt <= 6; attempt++) {
            workflow.executeNext();
            BuildClaimDto claim = claimBuild();
            assertTrue(claim != null, () ->
                workflow.recent("p").getFirst().message());
            if (build == null) build = claim.task().id();
            assertEquals(build, claim.task().id());
            assertEquals("a".repeat(40), claim.task().commitSha());
            assertEquals(ref, claim.task().refName());
            String failedStage = switch (trigger) {
                case "MANUAL" -> "docker-transient";
                case "RESOURCE_LOW" -> "resource-exhausted";
                case "CRON" -> "dependency-transient";
                default -> "source-transient";
            };
            if ("WORKER_OFFLINE".equals(trigger)) {
                builds.reserveExecution(claim.leaseId());
                db.update("UPDATE spk_build_tasks SET lease_until=0 WHERE id=?",
                    build);
                assertTrue(builds.safeToRecoverTimeout(build));
            } else {
                if ("RESOURCE_LOW".equals(trigger)) builds.reserveExecution(claim.leaseId());
                builds.finish(build,
                    claim.leaseId(),
                    null,
                    failedStage,
                    List.of("claimed:0", "fetch-source:1", failedStage + ":2"),
                    null,
                    null,
                    null,
                    null,
                    null);
            }
            db.update("UPDATE upstream_workflow_runs SET available_at=0 WHERE id=?",
                id);
            db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json,?,0) WHERE run_id=?",
                "$." + step + ".readyAt",
                id);
            workflow.executeNext();
            assertEquals("FAILED", workflow.recent("p").getFirst().state());
            BuildRecoveryDto budget = builds.recovery(builds.progress(build).task());
            assertEquals(2, budget.limit());
            assertEquals(Math.max(0, attempt - 4), budget.used());
            if (attempt < 6) assertTrue(budget.earliestAt() != null);
            else assertTrue(budget.earliestAt() == null && budget.message().contains("上限"));
            if (attempt < 4) {
                workflow.retry("p", id, step);
                continue;
            }
            if (attempt == 4) {
                assertTrue(workflow.checkPlatformSchedule("p", tick++));
                assertTrue(lastDecision().contains("分钟"), lastDecision());
            }
            db.update("UPDATE upstream_workflow_runtime SET nodes_json=json_set(nodes_json,?,1) WHERE run_id=?",
                "$." + step + ".completedAt",
                id);
            assertTrue(workflow.checkPlatformSchedule("p", tick++));
            if (attempt < 6) {
                assertTrue(lastDecision().contains("已从失败节点补试"),
                    lastDecision());
                assertEquals("QUEUED", builds.progress(build).task().state());
                assertTrue(workflow.checkPlatformSchedule("p", tick++));
                assertTrue(lastDecision().contains("等待中的任务"),
                    lastDecision());
            } else {
                assertTrue(lastDecision().contains("自动补试上限"),
                    lastDecision());
                assertEquals("WORKER_OFFLINE".equals(trigger) ? "TIMED_OUT" : "FAILED",
                    builds.progress(build).task().state());
            }
            assertEquals(1, workflow.recent("p").size());
            assertEquals(id, workflow.recent("p").getFirst().id());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "legacy", "executed" })
    void resourceFailureCannotReplayACommandOrUnknownAttempt(String protocol) throws Exception {
        BuildClaimDto claim = startApplication();
        String id = claim.task().id();
        if ("executed".equals(protocol)) {
            builds.reserveExecution(claim.leaseId());
            builds.grantExecution(id, claim.leaseId());
        }
        builds.finish(id,
            claim.leaseId(),
            null,
            "resource-exhausted",
            List.of("claimed:0", "fetch-source:1", "resource-exhausted:2"),
            null,
            null,
            null,
            null,
            null);
        assertFalse(builds.unstartedPreparation(builds.progress(id).task()));
    }

    @Test
    void lateResponseCannotReplaceTheNewerObservationOrCreateAnotherRun() {
        bind(recipe(false, true));
        long tick = System.currentTimeMillis();
        when(versions.preview("https://github.com/team/repo",
                "BRANCH",
                "main",
                "main"))
            .thenAnswer(invocation -> {
                assertTrue(workflow.checkPlatformSchedule("p", tick + 1));
                return new UpstreamCandidateDto("BRANCH",
                    "main",
                    "a".repeat(40));
            })
            .thenReturn(new UpstreamCandidateDto("BRANCH", "main", "b".repeat(40)));
        assertTrue(workflow.checkPlatformSchedule("p", tick));
        assertEquals("b".repeat(40),
            projects.latestCheck("p").candidate().commitSha());
        assertEquals(1, workflow.recent("p").size());
        assertEquals("SKIPPED",
            db.queryForObject("SELECT outcome FROM upstream_workflow_schedule_checks WHERE scheduled_at=?",
                String.class,
                tick));
    }

    @Test
    void neverRecoversCancelledMismatchedOrSupersededManualRuns() {
        bind(recipe(false, true));
        String id = enqueue("a", "MANUAL").run().getId();
        db.update("UPDATE upstream_workflow_runs SET state='FAILED',created_at=1 WHERE id=?",
            id);
        UpstreamCandidateDto candidate = new UpstreamCandidateDto("BRANCH",
            "main",
            "a".repeat(40));
        String repo = "https://github.com/team/repo";
        UpstreamCheckDto unchanged = new UpstreamCheckDto(candidate,
            "UNCHANGED",
            "2026-02-02T00:00:00Z",
            repo,
            null);
        workflow.enqueueScheduled("p",
            new UpstreamCheckDto(candidate,
                "UNCHANGED",
                unchanged.checkedAt(),
                repo,
                "other"));
        assertTrue(lastDecision().contains("凭证"), lastDecision());
        String newer = enqueue("b", "CRON").run().getId();
        db.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE id=?",
            newer);
        workflow.enqueueScheduled("p", unchanged);
        assertTrue(lastDecision().contains("已有更新运行"), lastDecision());
        db.update("INSERT INTO upstream_workflow_cancellations(run_id,root_id,actor,requested_at,completed_at) VALUES(?,?,'admin',2,3)",
            id,
            id);
        workflow.enqueueScheduled("p", unchanged);
        assertTrue(lastDecision().contains("取消"), lastDecision());
        assertEquals(2, workflow.recent("p").size());
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM upstream_workflow_schedule_checks WHERE outcome='STARTED'",
                Integer.class));
    }

    private String lastDecision() {
        return db.queryForObject("SELECT detail FROM upstream_workflow_schedule_checks ORDER BY rowid DESC LIMIT 1",
            String.class);
    }

    @Test
    void scheduledCheckNeverRetriesTheFailedNodeOfAnOlderRevision() {
        String original = recipe(false, false);
        String locked = recipe(false, true);
        UpstreamWorkflowDto prior = bind(original);
        String failed = enqueue("a", "CRON").run().getId();
        db.update("UPDATE upstream_workflow_runs SET state='FAILED' WHERE id=?",
            failed);
        workflow.migrateToolchain("p",
            prior.revision(),
            original,
            locked,
            "admin");
        when(versions.preview("https://github.com/team/repo",
                "BRANCH",
                "main",
                "main")).thenReturn(new UpstreamCandidateDto("BRANCH", "main", "a".repeat(40)));
        assertTrue(workflow.checkPlatformSchedule("p", System.currentTimeMillis()));
        assertEquals("原运行已失败，执行批次或流程修订不同，不自动补试。",
            db.queryForObject("""
                SELECT detail FROM upstream_workflow_schedule_checks
                WHERE outcome='SKIPPED' AND run_id=?
                """,
                String.class,
                failed));
        EnqueuedRun current = enqueue("a", "MANUAL");
        assertTrue(current.created());
        db.update("UPDATE upstream_workflow_runs SET state='FAILED' WHERE id=?",
            current.run().getId());
        assertEquals(current.run().getId(), enqueue("a", "CRON").run().getId());
    }

    @Test
    void rejectsStaleUnapprovedOrChangedRecipes() {
        String original = recipe(false, false);
        String rev = bind(original).revision();
        String locked = recipe(false, true);
        assertThrows(UpstreamException.class, () ->
            workflow.migrateToolchain("p", null, original, locked, "admin"));
        assertThrows(UpstreamException.class, () ->
            workflow.migrateToolchain("p", "stale", original, locked, "admin"));
        for (String invalid : List.of(recipe(false, true, "echo compile", IMAGE, false),
            recipe(false, true, "echo changed", IMAGE, true),
            recipe(false,
                true,
                "echo compile",
                "sha256:" + "b".repeat(64),
                true),
            recipe(false, false))) {
            assertThrows(UpstreamException.class, () ->
                workflow.migrateToolchain("p", rev, original, invalid, "admin"));
        }
        String other = recipe(false, false);
        assertThrows(UpstreamException.class, () ->
            workflow.migrateToolchain("p", rev, other, locked, "admin"));
        assertEquals(rev, workflow.configuration("p").revision());
        UpstreamWorkflowDto migrated = workflow.migrateToolchain("p",
            rev,
            original,
            locked,
            "admin");
        assertThrows(UpstreamException.class, () ->
            workflow.migrateToolchain("p",
                migrated.revision(),
                locked,
                other,
                "admin"));
        assertEquals(locked,
            workflow.configuration("p").steps().getLast().value());
    }

    @Test
    void requiresAdminAndCsrfBeforeSwitching() throws Exception {
        String original = recipe(false, false);
        String rev = bind(original).revision();
        String locked = recipe(false, true);
        String body = """
        {"expectedRevision":"%s","fromRevision":"%s","toRevision":"%s"}
        """.formatted(rev, original, locked);
        mvc.perform(post(PATH)
                .with(user("member").roles("USER"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(post(PATH)
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        assertEquals(rev, workflow.configuration("p").revision());
        mvc.perform(post(PATH)
                .with(user("admin").roles("ADMIN"))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.steps[1].value").value(locked));
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM upstream_workflow_runs",
                Integer.class));
    }
}

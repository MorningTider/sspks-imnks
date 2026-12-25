package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.impl.WorkflowQueueing.EnqueuedRun;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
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
    private BuildPipelineService pipelines;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private UpstreamWorkflowMapper mapper;

    @Resource
    private WorkflowQueueing queue;

    @Resource
    private MockMvc mvc;

    @MockitoBean
    private GithubUpstreamVersionService versions;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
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
        assertEquals("该版本已存在运行记录。",
            db.queryForObject("""
                SELECT detail FROM upstream_workflow_schedule_checks
                WHERE outcome='SKIPPED' AND run_id=?
                """,
                String.class,
                failed));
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

package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowVerificationService;
import com.morningtider.spk.upstream.service.WorkflowVerificationService.Started;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模拟远端 Git 引用，其余均走真实编排、队列和审批存储。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-verification-test",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@AutoConfigureMockMvc
@Transactional
class WorkflowAutoVerifyTest {

    private static final String ADDRESS =
        "https://github.com/fixture/alpha-build";
    private static final String OTHER =
        "https://github.com/other-fixture/demo-tools";
    private static final String ROUTE =
        "/api/admin/upstream/projects/auto-verify";
    private static final String BODY = "{\"repository\":\"" + ADDRESS + "\"}";
    private static final UpstreamCandidateDto HEAD = new UpstreamCandidateDto("BRANCH",
        "trunk",
        "b".repeat(40));

    @MockitoBean
    private HttpsGitVersionLookup git;

    @Resource
    private MockMvc mvc;

    @Resource
    private WorkflowVerificationService verification;

    @Resource
    private UpstreamWorkflowService workflows;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private BuildPipelineService recipes;

    @Resource
    private JdbcTemplate sql;

    @Resource
    private UpstreamProjectMapper projectRows;

    @Resource
    private UpstreamWorkflowMapper workflowRows;

    @MockitoBean
    private GithubUpstreamVersionService versions;

    @Resource
    private WorkflowSnapshots snapshots;

    @Test
    void manualVerificationFreezesOnlyTheBuildAndCheck() throws Exception {
        when(git.defaultBranch(ADDRESS, null)).thenReturn(HEAD);
        when(versions.preview(ADDRESS, "BRANCH", "trunk", "")).thenReturn(HEAD);
        String project = verification.create(ADDRESS, "admin").projectId();
        UpstreamWorkflowDo row = workflowRows.selectById(project);
        String recipe = snapshots
            .readSteps(row.getStepsJson())
            .getLast()
            .value();
        row.setStepsJson(snapshots.write(List.of(new Step(Kind.RESOURCE, "GIT"),
                    new Step(Kind.BUILD_SPK, recipe),
                    new Step(Kind.VERIFY_SPK, "7.0-40000"),
                    new Step(Kind.APPROVAL, "auto"),
                    new Step(Kind.PUBLISH, "stable"))));
        workflowRows.updateById(row);
        UUID key = UUID.randomUUID();
        String url =
            "/api/admin/upstream/projects/{id}/workflow/runs/verify-only";
        mvc.perform(post(url, project)
                .param("revision", row.getRevision())
                .param("requestId", key.toString())
                .with(user("admin").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        Run run = workflows.startVerification(project, row.getRevision(), key);
        assertEquals(snapshots.runId(project,
                "verify-only:" + row.getRevision() + ":" + key),
            run.id());
        assertEquals(List.of(Kind.RESOURCE, Kind.BUILD_SPK, Kind.VERIFY_SPK),
            snapshots
                .readSteps(sql.queryForObject("SELECT steps_json FROM upstream_workflow_runs WHERE id=?",
                        String.class,
                        run.id()))
                .stream()
                .map(Step::kind)
                .toList());
        assertEquals(row, workflowRows.selectById(project));
        assertThrows(UpstreamException.class, () ->
            workflows.startVerification(project, "stale", UUID.randomUUID()));
    }

    @Test
    void separateAssemblyIsSupportedButSideEffectsAndMissingChecksAreRejected() {
        String graph = """
        [
          {"id":"build","kind":"BUILD_APPLICATION","value":"recipe","after":[]},
          {"id":"alert","kind":"GATE","after":["build"]},
          {"id":"pack","kind":"PACKAGE_SPK","value":"assembly","after":["build"],
           "values":{"inputs":[{"name":"application","type":"ARCHIVE","binding":{"stepId":"build","output":"archive"}}]}},
          {"id":"check","kind":"VERIFY_SPK","value":"7.1-42000","after":["pack"]}
        ]
        """;
        List<Step> steps = snapshots.readSteps(graph);
        Step check = new Step(Kind.VERIFY_SPK, "7.1-42000");
        assertEquals(List.of("build", "pack", "check"),
            WorkflowLaunch.verificationSteps(steps)
                .stream()
                .map(Step::id)
                .toList());
        assertThrows(UpstreamException.class, () ->
            WorkflowLaunch.verificationSteps(steps.subList(0, 3)));
        assertThrows(UpstreamException.class, () ->
            WorkflowLaunch.verificationSteps(snapshots.readSteps(graph.replace("[\"pack\"]", "[\"pack\",\"alert\"]"))));
        assertThrows(UpstreamException.class, () ->
            WorkflowLaunch.verificationSteps(List.of(new Step(Kind.USE_SPK, "existing"), check)));
    }

    @Test
    void repeatedRunsKeepAnApprovedRevisionOutsideRecentHistory() {
        when(git.defaultBranch(ADDRESS, null)).thenReturn(HEAD);
        String project = verification.create(ADDRESS, "admin").projectId();
        UpstreamWorkflowDto original = workflows.configuration(project);
        String revision = original.steps().getLast().value();
        for (int index = 0; index < 50; index++) {
            recipes.approveVerification(project, "admin");
        }
        assertFalse(recipes
                .list(project)
                .stream()
                .anyMatch(item -> item.id().equals(revision)));
        when(git.lookup(ADDRESS, "BRANCH", "trunk", null)).thenReturn(HEAD);
        Run first = workflows.start(project);
        Run second = workflows.start(project);
        assertNotEquals(first.id(), second.id());
        workflows.save(project, original, "admin");
        assertEquals(revision,
            workflows.configuration(project).steps().getLast().value());
    }

    @Test
    void longRepositoryNameOnlyShortensTheDisplayLabel() {
        String address =
            "https://github.com/" + "a".repeat(39) + "/" + "b".repeat(100);
        when(git.defaultBranch(address, null)).thenReturn(HEAD);
        Started started = verification.create(address + "/", "admin");
        UpstreamProjectDto project = projects.read(started.projectId());
        assertEquals(120, project.name().length());
        assertEquals(address, project.repository());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void rejectsChangesDuringRemoteVerificationWithoutEnqueuing(boolean changeProject) {
        when(git.defaultBranch(ADDRESS, null)).thenReturn(HEAD);
        String id = verification.create(ADDRESS, "admin").projectId();
        when(git.lookup(ADDRESS, "BRANCH", "trunk", null)).thenAnswer(invocation -> {
                if (changeProject) {
                    UpstreamProjectDo edited = new UpstreamProjectDo();
                    edited.setId(id);
                    edited.setRepository(OTHER);
                    assertEquals(1, projectRows.updateById(edited));
                } else {
                    UpstreamWorkflowDo edited = new UpstreamWorkflowDo();
                    edited.setProjectId(id);
                    edited.setRevision("changed");
                    assertEquals(1, workflowRows.updateById(edited));
                }
                return HEAD;
            });
        UpstreamException failure = assertThrows(UpstreamException.class, () ->
            workflows.start(id));
        assertEquals(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED.getCode(),
            failure.getErrorCode());
        assertEquals(1,
            sql.queryForObject("SELECT count(*) FROM upstream_workflow_runs WHERE project_id=?",
                Integer.class,
                id));
    }

    @Test
    void freshDefaultBranchAndRepeatedManualRunAreDistinct() {
        when(git.defaultBranch(ADDRESS, null)).thenReturn(HEAD);
        Started initial = verification.create(ADDRESS + "/", "admin");
        String project = initial.projectId();
        assertEquals("trunk", projects.read(project).refName());
        UpstreamWorkflowDto flow = workflows.configuration(project);
        assertFalse(flow.scheduled());
        assertEquals(List.of(Kind.RESOURCE, Kind.BUILD_SPK),
            flow.steps().stream().map(Step::kind).toList());
        assertEquals(BuildPipelineDto.AUTO_VERIFY_TEMPLATE,
            recipes.list(project).getFirst().template());
        assertEquals("AUTO_VERIFY",
            workflows.adaptationCoverage(project, flow).getFirst().strategy());
        when(git.lookup(ADDRESS, "BRANCH", "trunk", null)).thenReturn(HEAD);
        workflows.executeNext(); // Git 快照
        workflows.executeNext(); // 构建入队
        Run again = workflows.start(project);
        assertNotEquals(initial.run().id(), again.id());
        workflows.executeNext(); // Git 快照
        workflows.executeNext(); // 构建入队
        assertEquals(2,
            sql.queryForObject("SELECT COUNT(DISTINCT id) FROM spk_build_tasks WHERE commit_sha=?",
                Integer.class,
                HEAD.commitSha()));
        assertThrows(UpstreamException.class, () ->
            verification.enable(project, "admin"));
        assertEquals(1, recipes.list(project).size());
        assertEquals(flow.revision(),
            workflows.configuration(project).revision());
        assertThrows(UpstreamException.class, () ->
            workflows.save(project,
                new UpstreamWorkflowDto(false,
                    flow.revision(),
                    List.of(new Step(Kind.RESOURCE, "GIT"),
                        new Step(Kind.BUILD_SPK,
                            flow.steps().getLast().value()),
                        new Step(Kind.GATE, "extra"))),
                "admin"));
    }

    @Test
    void enablesTagProjectButWillNotReplaceItsExistingFlow() throws Exception {
        UpstreamProjectDto project = projects.save(null,
            new UpstreamProjectDto(null,
                "Tag project",
                OTHER,
                "TAG",
                "release-a",
                "",
                null,
                null,
                false,
                "",
                "",
                null));
        when(git.lookup(OTHER, "TAG", "release-a", null)).thenReturn(new UpstreamCandidateDto("TAG", "release-a", "c".repeat(40)));
        mvc.perform(post("/api/admin/upstream/projects/{id}/workflow/auto-verify",
                project.id())
                .with(user("admin").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.state").value("QUEUED"));
        assertThrows(UpstreamException.class, () ->
            verification.enable(project.id(), "admin"));
        verify(git).lookup(OTHER, "TAG", "release-a", null);
    }

    @Test
    void lookupFailureCreatesNoPartialProjectOrRecipe() {
        when(git.defaultBranch(ADDRESS, null)).thenThrow(new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED));
        assertThrows(UpstreamException.class, () ->
            verification.create(ADDRESS, "admin"));
        verify(git, times(3)).defaultBranch(ADDRESS, null);
        assertEquals(0, projects.list().size());
        assertEquals(0,
            sql.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions",
                Integer.class));
    }

    @Test
    void onlyAdminWithCsrfCanStartAndOnlyByRepository() throws Exception {
        mvc.perform(post(ROUTE)
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY)
                .with(user("member").roles("USER"))
                .with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(ROUTE)
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY)
                .with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(post(ROUTE)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"repository\":\"" +
                        ADDRESS +
                        "\",\"command\":\"ignored\"}")
                .with(user("admin").roles("ADMIN"))
                .with(csrf())).andExpect(status().isBadRequest());
        assertThrows(UpstreamException.class, () ->
            verification.create(ADDRESS + "?ref=other", "admin"));
        verifyNoInteractions(git);
        when(git.defaultBranch(ADDRESS, null)).thenReturn(HEAD);
        mvc.perform(post(ROUTE)
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY)
                .with(user("admin").roles("ADMIN"))
                .with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.projectId").isNotEmpty())
            .andExpect(jsonPath("$.data.run.state").value("QUEUED"));
    }
}

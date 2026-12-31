package com.morningtider.spk.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.dto.AiRecipeRepairDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import com.morningtider.spk.ai.dto.AiRecipeSuggestionDto;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.ai.service.AiRecipeRepairService;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * 临时项目与模拟 Worker 核对受限试构建的输入、证据和人工审批。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-trial-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@Transactional
class RestrictedRecipeReplayTest {

    private static final String IMAGE = "sha256:" + "d".repeat(64);
    private static final String COMMIT = "a".repeat(40);
    private static final String INFO = """
    package="fixture"
    version="2.0-1"
    arch="geminilake"
    os_min_ver="7.0-40000"
    description="Original"
    maintainer="SPK Platform"
    """;

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSession session;

    @Resource
    private ObjectMapper json;

    @Resource
    private AiRecipeRepairService repairs;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private BuildTaskService tasks;

    @MockitoBean
    private UpstreamAnalysisService analysis;

    @MockitoBean
    private AiProviderService provider;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("trial.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            storage.resolve("dependencies").toString());
        properties.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            storage.resolve("images").toString());
    }

    @BeforeEach
    void project() {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch,deployment_policy)
            VALUES('p','Repository','https://github.com/team/repo','BRANCH','main','main','CONTAINER_ALLOWED')
            """);
    }

    private void failed(String pipeline) {
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES('failed','p','https://github.com/team/repo','BRANCH','main',?,?,'FAILED',?,?)
            """,
            COMMIT,
            IMAGE,
            Instant.now().toString(),
            pipeline);
    }

    private void proposed(String id,
        String pipeline,
        String field,
        String before,
        String after) {
        String changes = json
            .createObjectNode()
            .set(field,
                json
                    .createObjectNode()
                    .put("before", before)
                    .put("after", after))
            .toString();
        db.update("INSERT INTO spk_ai_recipe_repairs VALUES(?,'failed',?,1,'SUGGESTED',?)",
            id,
            pipeline,
            changes);
    }

    private BuildClaimDto claim(boolean compose, int version) {
        return tasks.claim(true,
            true,
            version,
            true,
            true,
            true,
            compose,
            true,
            WorkerLease.LOCAL_ACCOUNT);
    }

    private BuildPipelineDto recipe(boolean compose) {
        String template = compose ? "compose" : "buildkit-shell";
        String output = compose ? "compose.yaml" : "dist";
        BuildPipelineStageDto step = new BuildPipelineStageDto("step",
            IMAGE,
            ".",
            compose ? "" : "make dist",
            output,
            template,
            "build",
            List.of(),
            null);
        BuildPipelineDto request = new BuildPipelineDto(null,
            "p",
            template,
            IMAGE,
            ".",
            output,
            INFO +
                (compose
                    ? "install_dep_packages=\"ContainerManager>=1432\"\n"
                    : ""),
            "#!/bin/sh\nexit 0",
            null,
            null,
            null,
            null,
            null,
            "build",
            null,
            List.of(step),
            null,
            null,
            null);
        BuildPipelineDto saved = pipelines.create("p", request);
        return pipelines.approve("p", saved.id(), "admin");
    }

    private void matchingFailures() {
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            SELECT 'next',project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id
            FROM spk_build_tasks WHERE id='failed'
            """);
        for (String id : List.of("failed", "next")) {
            db.update("UPDATE spk_build_tasks SET lease_id=? WHERE id=?",
                id,
                id);
            db.update("INSERT INTO spk_build_failures VALUES(?,?,'custom-stage-1')",
                id,
                id);
            db.update("""
                INSERT INTO spk_build_attempt_phases(attempt_id,task_id,position,stage,elapsed_millis,finished_at)
                VALUES(?,?,1,'custom-stage-1',5,?),(?,?,-1,'attempt-failed',5,?)
                """,
                id,
                id,
                Instant.now().toString(),
                id,
                id,
                Instant.now().toString());
            db.update("INSERT INTO spk_build_attempt_logs VALUES(?,?,?)",
                id,
                id,
                "SPK build stage logs " +
                    id +
                    "\n{\"custom-stage-1\":\"output directory missing\"}");
        }
    }

    @Test
    void reuseOnlyWithSameApprovalInputsStageAndOutputCreatesAnotherIsolatedReplay() {
        BuildPipelineDto approved = recipe(false);
        failed(approved.id());
        matchingFailures();
        proposed("first", approved.id(), "artifactPath", "dist", "output");
        AiRecipeRepairRecordDto prior = repairs
            .replay("p", "failed", "first", "original")
            .getFirst();
        db.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE id=?",
            prior.replayId());
        db.update("UPDATE spk_build_replays SET result_sha256=? WHERE repair_id='first'",
            "d".repeat(64));
        assertTrue(repairs.candidates("p", "next").isEmpty());
        pipelines.approve("p", prior.revisionId(), "reviewer");
        assertEquals("first", repairs.candidates("p", "next").getFirst().id());
        assertTrue(repairs.candidates("other", "next").isEmpty());
        db.update("INSERT INTO spk_replay_git_revocations(task_id) VALUES('failed')");
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("DELETE FROM spk_replay_git_revocations WHERE task_id='failed'");
        for (String task : List.of("failed", "next")) {
            db.update("INSERT INTO spk_build_image_evidence VALUES(?,?,?,'linux/amd64')",
                task,
                task,
                "sha256:" + "a".repeat(64));
        }
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("DELETE FROM spk_build_image_evidence WHERE task_id IN ('failed','next')");
        db.update("INSERT INTO spk_build_task_archives VALUES('next','input',?)",
            "b".repeat(64));
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("DELETE FROM spk_build_task_archives WHERE task_id='next'");
        db.update("INSERT INTO spk_build_targets VALUES('next','linux/arm64')");
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("DELETE FROM spk_build_targets WHERE task_id='next'");
        db.update("UPDATE spk_build_attempt_logs SET output=replace(output,'missing','invalid') WHERE task_id='next'");
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("UPDATE spk_build_attempt_logs SET output=replace(output,'invalid','missing') WHERE task_id='next'");
        db.update("UPDATE spk_build_tasks SET commit_sha=? WHERE id='next'",
            "c".repeat(40));
        session.clearCache();
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("UPDATE spk_build_tasks SET commit_sha=? WHERE id='next'",
            COMMIT);
        session.clearCache();
        AiRecipeRepairRecordDto submitted = repairs
            .reuse("p", "next", "first", "user")
            .getFirst();
        assertEquals("first", submitted.reusedFrom());
        assertNull(submitted.approvedBy());
        assertNull(submitted.digest());
        assertEquals("QUEUED", submitted.replayState());
        assertTrue(claim(true, 16).task().replay());
        assertThrows(BuildException.class, () ->
            pipelines.approve("p", submitted.revisionId(), "user"));
        assertThrows(AiException.class, () ->
            repairs.reuse("p", "next", "first", "user"));
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM spk_artifacts",
                Integer.class));
    }

    @Test
    void composeKeepsManifestAndDependencies() {
        BuildPipelineDto approved = recipe(true);
        failed(approved.id());
        String info = approved.packageInfo();
        proposed("info",
            approved.id(),
            "packageInfo",
            info,
            info.replace("Original", "Revised"));
        proposed("path",
            approved.id(),
            "artifactPath",
            "compose.yaml",
            "alt/compose.yaml");
        proposed("deps",
            approved.id(),
            "packageInfo",
            info,
            info.replace("ContainerManager>=1432",
                "ContainerManager>=1432:extra"));
        assertThrows(AiException.class, () ->
            repairs.replay("p", "failed", "path", "admin"));
        assertThrows(AiException.class, () ->
            repairs.replay("p", "failed", "deps", "admin"));
        repairs.replay("p", "failed", "info", "admin");
        assertNull(claim(false, 16));
        BuildClaimDto trial = claim(true, 16);
        assertTrue(trial.task().replay());
        assertEquals("compose.yaml", trial.pipeline().artifactPath());
        assertEquals(approved.serviceScript(),
            trial.pipeline().serviceScript());
        assertTrue(trial.pipeline().packageInfo().contains("Revised"));
        assertNull(trial.pipeline().approvedBy());
    }

    @Test
    void modelCannotInjectNewCommandsPathsOrPermissionsIntoCompose() {
        BuildPipelineDto approved = recipe(true);
        failed(approved.id());
        when(provider.suggestRecipe(anyString(), anyString(), any(), anyString())).thenReturn(new AiRecipeSuggestionDto("model",
                "CONTAINER",
                "npm",
                "other",
                "other/compose.yaml",
                "description=\"Reviewed\"\ninstall_dep_packages=\"extra\"\nignored command",
                "other",
                "Review"));
        AiRecipeRepairDto fix = repairs.repair("p",
            "failed",
            COMMIT,
            "model",
            "Missing description");
        assertEquals(List.of("packageInfo"), fix.changedFields());
        repairs.replay("p", "failed", fix.repairId(), "admin");
        BuildClaimDto trial = claim(true, 16);
        String actual = trial.pipeline().packageInfo();
        assertTrue(actual.contains("Reviewed"));
        assertTrue(actual.contains("ContainerManager>=1432"));
        assertTrue(!actual.contains("extra") && !actual.contains("ignored command"));
        assertEquals(approved.artifactPath(), trial.pipeline().artifactPath());
    }

    @Test
    void buildKitKeepsExecutorAndRequiresCapableWorker() {
        BuildPipelineDto approved = recipe(false);
        failed(approved.id());
        proposed("template",
            approved.id(),
            "template",
            "buildkit-shell",
            "npm");
        proposed("output", approved.id(), "artifactPath", "dist", "build");
        assertThrows(AiException.class, () ->
            repairs.replay("p", "failed", "template", "admin"));
        repairs.replay("p", "failed", "output", "admin");
        assertNull(claim(true, 15));
        BuildClaimDto trial = claim(true, 16);
        assertTrue(trial.task().replay());
        assertEquals("buildkit-shell", trial.pipeline().template());
        assertEquals("build", trial.pipeline().artifactPath());
        assertEquals("make dist",
            trial.pipeline().stages().getFirst().command());
        assertThrows(BuildException.class, () ->
            pipelines.approve("p", trial.pipeline().id(), "admin"));
    }

    @Test
    void isolatedScriptNeedsCompleteEvidenceAndSeparateApproval() throws Exception {
        failed(null);
        db.update("INSERT INTO spk_build_scripts VALUES('failed',?,'.','echo sample')",
            IMAGE);
        when(provider.suggestRecipe(anyString(), anyString(), any(), anyString())).thenReturn(new AiRecipeSuggestionDto("model",
                "NATIVE",
                "npm",
                "app",
                "other",
                "other",
                "other",
                "Use app"));
        AiRecipeRepairDto fix = repairs.repair("p",
            "failed",
            COMMIT,
            "model",
            "Working directory missing");
        assertEquals(List.of("workDirectory"), fix.changedFields());
        assertNull(fix.suggestion().serviceScript());
        repairs.replay("p", "failed", fix.repairId(), "admin");
        assertThrows(AiException.class, () ->
            repairs.approveScript("p", "failed", fix.repairId(), "admin"));
        BuildClaimDto trial = claim(true, 16);
        assertTrue(trial.task().replay());
        assertEquals("echo sample", trial.script().command());
        assertEquals("app", trial.script().workDirectory());
        assertNull(trial.pipeline());
        String task = trial.task().id();
        assertThrows(BuildException.class, () ->
            tasks.finish(task,
                trial.leaseId(),
                null,
                null,
                List.of("claimed:0", "report-script:1"),
                null,
                null,
                null,
                null,
                null,
                true));
        tasks.finish(task,
            trial.leaseId(),
            null,
            null,
            List.of("claimed:0",
                "fetch-source:1",
                "custom-stage-1:2",
                "report-script:3"),
            null,
            null,
            null,
            null,
            null,
            true);
        assertThrows(AiException.class, () ->
            repairs.approveScript("other", "failed", fix.repairId(), "admin"));
        repairs.approveScript("p", "failed", fix.repairId(), "reviewer");
        AiRecipeRepairRecordDto reviewed = repairs
            .history("p", "failed")
            .getFirst();
        assertEquals("reviewer", reviewed.approvedBy());
        matchingFailures();
        db.update("INSERT INTO spk_build_scripts VALUES('next',?,'.','echo unrelated')",
            IMAGE);
        assertTrue(repairs.candidates("p", "next").isEmpty());
        db.update("UPDATE spk_build_scripts SET command='echo sample' WHERE task_id='next'");
        session.clearCache();
        assertEquals(fix.repairId(),
            repairs.candidates("p", "next").getFirst().id());
        AiRecipeRepairRecordDto reused = repairs
            .reuse("p", "next", fix.repairId(), "admin")
            .getFirst();
        assertEquals("script:next", reused.originalRevisionId());
        assertNull(reused.approvedBy());
        assertNull(reused.digest());
        assertEquals(64, reviewed.digest().length());
        assertEquals("SUCCEEDED", reviewed.replayState());
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM spk_build_script_outputs WHERE task_id=?",
                Integer.class,
                task));
        assertEquals(0,
            db.queryForObject("SELECT count(*) FROM spk_build_pipeline_revisions WHERE project_id='p'",
                Integer.class));
    }

    @Test
    void refusesChangingScriptBodyOrReplayingBoundInputs() {
        failed(null);
        db.update("INSERT INTO spk_build_scripts VALUES('failed',?,'.','echo sample')",
            IMAGE);
        proposed("cmd",
            "script:failed",
            "command",
            "echo sample",
            "echo alternate");
        proposed("work", "script:failed", "workDirectory", ".", "app");
        assertThrows(AiException.class, () ->
            repairs.replay("p", "failed", "cmd", "admin"));
        db.update("INSERT INTO spk_build_script_io VALUES('failed',1)");
        assertThrows(AiException.class, () ->
            repairs.replay("p", "failed", "work", "admin"));
        assertNull(claim(true, 16));
    }
}

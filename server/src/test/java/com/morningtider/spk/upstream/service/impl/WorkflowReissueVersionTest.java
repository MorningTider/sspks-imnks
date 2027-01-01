package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.component.WorkflowPackageVersions;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 通过实际 SQLite 队列和审批配方验证重发、补试和旧预约共用的数字修订序列。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-reissue-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@Transactional
class WorkflowReissueVersionTest {

    private static final String FIRST = "a".repeat(40);
    private static final String SECOND = "b".repeat(40);

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowPackageVersions versions;

    @Resource
    private PlatformTransactionManager transactions;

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
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('p','Demo','https://github.com/example/demo','RELEASE','','')
            """);
        db.update("""
            INSERT INTO spk_build_pipeline_revisions(id,project_id,template,image,work_directory,
                artifact_path,package_info,service_script,approved_by)
            VALUES ('recipe','p','package','','.','app',?,'','admin')
            """,
            """
            package="demo"
            version="1.2-1"
            arch="x86_64"
            os_min_ver="7.0-40000"
            description="Demo"
            """);
    }

    @Test
    void attachmentChangeAndReturnToOldIdentityAllocateNewRevisions() {
        UpstreamWorkflowRunDo legacy = run("legacy", null);
        assertEquals("1.2-1",
            versions.reserveTag(legacy, FIRST, "recipe", "1.2"));
        UpstreamWorkflowRunDo attachment = reissue("attachment");
        assertEquals("1.2-2",
            versions.reserveTag(attachment, FIRST, "recipe", "1.2"));
        assertEquals("1.2-2",
            versions.reserveTag(attachment, FIRST, "recipe", "1.2"));
        assertEquals("1.2-3",
            versions.reserveTag(reissue("moved"), SECOND, "recipe", "1.2"));
        assertEquals("1.2-4",
            versions.reserveTag(reissue("returned"), FIRST, "recipe", "1.2"));
        assertEquals("1.2-2",
            versions.reserveTag(attachment, FIRST, "recipe", "1.2"));
        assertEquals("1.2-1",
            versions.reserveTag(legacy, FIRST, "recipe", "1.2"));
        assertEquals("1.2-5", versions.reserve(legacy, SECOND, "recipe"));
    }

    @Test
    void reissueOverridesFixedTagOnlyForTheMarkedRunAndUsesDeletedPublicationHigh() {
        UpstreamWorkflowRunDo ordinary = run("first", null);
        db.update("""
            INSERT INTO upstream_release_runs(run_id,project_id,is_reissue,identity_key,generation)
            VALUES ('first','p',0,'original','first')
            """);
        db.update("INSERT INTO spk_deleted_publication_highs VALUES ('demo','x86_64','1.2-40')");
        assertEquals("1.2",
            versions.resolveTag(ordinary, FIRST, "recipe", "1.2", false));
        UpstreamWorkflowRunDo changed = reissue("changed");
        assertEquals("1.2-41",
            versions.resolveTag(changed, FIRST, "recipe", "1.2", false));
        assertEquals("1.2-41",
            versions.reserveTag(changed, FIRST, "recipe", "1.2"));
        assertEquals("1.2",
            versions.resolveTag(ordinary, FIRST, "recipe", "1.2", false));
        assertEquals("1.2-42",
            versions.reserveTag(ordinary, FIRST, "recipe", "1.2"));
    }

    @Test
    void numberedTagSharesOneRevisionAcrossMatrixChildrenAndRetry() {
        UpstreamWorkflowRunDo original = run("original", null);
        assertEquals("1.2-27",
            versions.reserveTag(original, FIRST, "recipe", "1.2-27"));
        reissue("matrix");
        UpstreamWorkflowRunDo x86 = run("x86", "matrix");
        UpstreamWorkflowRunDo arm = run("arm", "matrix");
        UpstreamWorkflowRunDo nested = run("nested", "arm");
        assertEquals("1.2-28",
            versions.resolveTag(x86, FIRST, "recipe", "1.2-27", false));
        assertEquals("1.2-28",
            versions.resolveTag(arm, FIRST, "recipe", "1.2-27", false));
        assertEquals("1.2-28",
            versions.resolveTag(nested, FIRST, "recipe", "1.2-27", false));
        assertEquals("1.2-29",
            versions.reserveTag(original, FIRST, "recipe", "1.2-28"));
        assertEquals("1.2-27",
            versions.reserveTag(original, FIRST, "recipe", "1.2-27"));
    }

    @Test
    void interruptedEnqueueRollsBackItsReservationBeforeNextRun() {
        UpstreamWorkflowRunDo changed = reissue("interrupted");
        TransactionTemplate task = new TransactionTemplate(transactions);
        task.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        task.executeWithoutResult(status -> {
            assertEquals("1.2-1",
                versions.reserveTag(changed, FIRST, "recipe", "1.2"));
            status.setRollbackOnly();
        });
        assertEquals("1.2-1",
            versions.reserveTag(reissue("next"), SECOND, "recipe", "1.2"));
        assertEquals("1.2-2",
            versions.reserveTag(changed, FIRST, "recipe", "1.2"));
    }

    @Test
    void exhaustedRevisionDoesNotWrapAround() {
        db.update("INSERT INTO spk_deleted_publication_highs VALUES ('demo','x86_64','1.2-999999999')");
        UpstreamWorkflowRunDo changed = reissue("exhausted");
        assertThrows(UpstreamException.class, () ->
            versions.reserveTag(changed, FIRST, "recipe", "1.2"));
    }

    private UpstreamWorkflowRunDo reissue(String id) {
        UpstreamWorkflowRunDo run = run(id, null);
        db.update("""
            INSERT INTO upstream_release_runs(run_id,project_id,is_reissue,identity_key,generation)
            VALUES (?,'p',1,?,?)
            """,
            id,
            id,
            id);
        return run;
    }

    private UpstreamWorkflowRunDo run(String id, String parent) {
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setId(id);
        run.setProjectId("p");
        run.setRevision("flow");
        run.setStepsJson("[]");
        run.setCandidateJson(parent == null ? "{}" : "{\"parentRunId\":\"" + parent + "\"}");
        run.setState("RUNNING");
        runs.enqueue(run);
        return run;
    }
}

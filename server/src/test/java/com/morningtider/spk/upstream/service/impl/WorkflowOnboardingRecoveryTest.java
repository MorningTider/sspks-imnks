package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowOnboardingService;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** 独立 SQLite 事务模拟停机、授权撤销和审批过程失败。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-trial-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
class WorkflowOnboardingRecoveryTest {

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("onboarding.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @Resource
    private JdbcTemplate db;

    @Resource
    private WorkflowOnboardingService onboarding;

    @MockitoSpyBean
    private UpstreamProjectService projects;

    @MockitoSpyBean
    private UpstreamAnalysisService analysis;

    @MockitoSpyBean
    private UpstreamWorkflowService workflows;

    private static final String COMMIT = "b".repeat(40);
    private static final UpstreamWorkflowSetupDto SETUP =
        new UpstreamWorkflowSetupDto(COMMIT,
            null,
            null,
            true,
            null,
            new UpstreamWorkflowSetupDto.Release("Demo",
                "v2",
                "app.spk",
                "sha256:" + "b".repeat(64),
                "app.spk"),
            4,
            null,
            UpstreamWorkflowSetupDto.ApprovalMode.MANUAL);

    private static UpstreamCheckDto check(String ref) {
        return new UpstreamCheckDto(new UpstreamCandidateDto("RELEASE", ref, COMMIT),
            "ADDED",
            "2026-01-01T00:00:00Z");
    }

    @BeforeEach
    void submit() {
        db.update("DELETE FROM upstream_workflow_onboarding");
        db.update("DELETE FROM upstream_projects WHERE id='p'");
        db.update("DELETE FROM spk_account_roles WHERE username='admin'");
        db.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES('p','Demo','https://github.com/example/demo','RELEASE','','main')");
        doReturn(check("v2")).when(projects).latestCheck("p");
        WorkflowOnboardingDto first = onboarding.submit("p", SETUP, "admin");
        assertEquals(first, onboarding.submit("p", SETUP, "admin"));
        assertThrows(UpstreamException.class, () ->
            onboarding.submit("p", SETUP, "other"));
    }

    @Test
    void rollbackInterruptedClaimAndResumeOnce() {
        doAnswer(invocation -> {
            throw new AssertionError("interrupted");
        })
            .doReturn(new UpstreamWorkflowDto(true, "revision", List.of()))
            .when(workflows)
            .initialize("p", SETUP, "admin");
        assertThrows(AssertionError.class, () -> onboarding.applyNext());
        assertEquals("PENDING", onboarding.receipt("p").state());
        onboarding.applyNext();
        assertEquals("ENABLED", onboarding.receipt("p").state());
        assertNull(db.queryForObject("SELECT request_json FROM upstream_workflow_onboarding",
                String.class));
    }

    @Test
    void failingInitializationRollsBackWritesAndDiscardsDraft() {
        doAnswer(invocation -> {
            db.update("UPDATE upstream_projects SET name='changed' WHERE id='p'");
            throw new IllegalStateException("internal error");
        })
            .when(workflows)
            .initialize("p", SETUP, "admin");
        onboarding.applyNext();
        assertEquals("Demo",
            db.queryForObject("SELECT name FROM upstream_projects WHERE id='p'",
                String.class));
        assertEquals("FAILED", onboarding.receipt("p").state());
        assertNull(db.queryForObject("SELECT request_json FROM upstream_workflow_onboarding",
                String.class));
    }

    @Test
    void revokedAdminDoesNotEnableProject() {
        db.update("INSERT INTO spk_account_roles(username,account_role) VALUES('admin','USER')");
        onboarding.applyNext();
        assertEquals("FAILED", onboarding.receipt("p").state());
        verify(workflows, never()).initialize("p", SETUP, "admin");
    }

    @Test
    void rejectsChangedReferenceAndExpiredRequests() {
        doReturn(check("v3")).when(projects).latestCheck("p");
        onboarding.applyNext();
        assertEquals("FAILED", onboarding.receipt("p").state());
        doReturn(check("v2")).when(projects).latestCheck("p");
        onboarding.submit("p", SETUP, "admin");
        db.update("UPDATE upstream_workflow_onboarding SET submitted_at=0");
        onboarding.applyNext();
        assertEquals("FAILED", onboarding.receipt("p").state());
        verify(workflows, never()).initialize("p", SETUP, "admin");
    }

    @Test
    void discoveryResumesAfterLeaseExpiryAndNeverApproves() {
        doReturn(check("v2")).when(projects).check("p");
        doReturn(null).when(analysis).analyze("p", COMMIT);
        assertEquals("IDLE", onboarding.discovery("p").state());
        var receipt = onboarding.discover("p", "source", "admin");
        assertEquals(receipt, onboarding.discover("p", "source", "admin"));
        db.update("UPDATE upstream_workflow_discovery SET lease_until=? WHERE project_id='p'",
            System.currentTimeMillis() + 180000);
        onboarding.discoverNext();
        assertEquals("PENDING", onboarding.discovery("p").state());
        db.update("UPDATE upstream_workflow_discovery SET lease_until=1 WHERE project_id='p'");
        onboarding.discoverNext();
        onboarding.discoverNext();
        assertEquals("READY", onboarding.discovery("p").state());
        assertEquals(COMMIT, onboarding.discovery("p").commitSha());
        assertNull(db.queryForObject("SELECT project_json FROM upstream_workflow_discovery WHERE project_id='p'",
                String.class));
        verify(analysis).analyze("p", COMMIT);
        verify(workflows, never()).initialize("p", SETUP, "admin");
    }

    @Test
    void changedProjectOrRevokedDiscoveryDoesNotFetch() {
        onboarding.discover("p", "auto", "admin");
        db.update("UPDATE upstream_projects SET name='updated' WHERE id='p'");
        onboarding.discoverNext();
        assertEquals("FAILED", onboarding.discovery("p").state());
        onboarding.discover("p", "source", "admin");
        db.update("INSERT INTO spk_account_roles(username,account_role) VALUES('admin','USER')");
        onboarding.discoverNext();
        assertEquals("FAILED", onboarding.discovery("p").state());
        verify(projects, never()).check("p");
        verify(analysis, never()).analyze("p", COMMIT);
    }
}

package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.mapper.UpstreamResourceMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.service.impl.WorkflowQueueing.EnqueuedRun;
import jakarta.annotation.Resource;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 使用真实资源修订和 SQLite 队列验证入队快照，不下载附件。 */
@SpringBootTest(properties = {
        "platform.admin-password=workflow-resource-fixture",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@Transactional
class WorkflowFollowingResourcesTest {

    @Resource
    private JdbcTemplate db;

    @Resource
    private WorkflowQueueing queue;

    @Resource
    private WorkflowScheduling scheduling;

    @Resource
    private WorkflowSnapshots snapshots;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamResourceService resources;

    @Resource
    private UpstreamResourceMapper resourceMapper;

    @Resource
    private WorkflowQueries queries;

    private void release(int number, String suffix) {
        String location = """
        {"repository":"https://github.com/team/tools","tag":"v%d","suffix":"%s",
        "sha256":"%s","trackLatest":true,"packageId":"tool","packageVersion":"%d.0-1"}
        """.formatted(number,
            suffix,
            String.valueOf(number).repeat(64),
            number);
        db.update("""
            INSERT INTO spk_upstream_resource_revisions
              (id,resource_id,revision,name,type,location_json,archived,updated_at)
            VALUES (?, 'tool', ?, 'Tools', 'RELEASE', ?, 0, ?)
            """,
            "r" + number,
            number,
            location,
            number);
        resourceMapper.recordCheck("r" + number,
            "series-" + suffix,
            System.currentTimeMillis(),
            null);
    }

    private UpstreamWorkflowDo workflow(String project, String source) {
        release(1, "_amd64.spk");
        String draft = """
        [{"id":"stable","kind":"RESOURCE","value":"RELEASE","after":[],
          "settings":{"confirmed":true,"resource":{"id":"tool","revisionId":"r1"}}},
         {"id":"latest","kind":"RESOURCE","value":"RELEASE","after":[],
          "settings":{"confirmed":true,"resource":{"id":"tool","revisionId":"r1","followLatest":true}}}]
        """;
        List<Step> steps = snapshots
            .readSteps(draft)
            .stream()
            .map(step -> resources.pin(step, null))
            .toList();
        UpstreamWorkflowDo row = new UpstreamWorkflowDo();
        row.setProjectId(project);
        row.setRevision("definition");
        row.setStepsJson(snapshots.write(steps));
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES(?,?, 'https://github.com/team/app', ?, 'main', 'main')
            """,
            project,
            project,
            source);
        db.update("""
            INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
            VALUES(?,1,?,?)
            """,
            project,
            row.getRevision(),
            row.getStepsJson());
        return row;
    }

    private void assertRelease(UpstreamWorkflowRunDo run, int number) {
        List<Step> steps = snapshots.readSteps(run.getStepsJson());
        assertEquals("r1", steps.getFirst().settings().resource().revisionId());
        Step followed = steps.getLast();
        assertEquals("r" + number, followed.settings().resource().revisionId());
        assertEquals(String.valueOf(number).repeat(64),
            followed.settings().resource().sha256());
        assertEquals("v" + number,
            followed
                .values()
                .inputs()
                .stream()
                .filter(input -> input.name().equals("tag"))
                .findFirst()
                .orElseThrow()
                .literal()
                .asText());
    }

    @ParameterizedTest
    @ValueSource(strings = { "BRANCH", "RELEASE" })
    void newRevisionTriggersOnceAndLeavesPreviousInputsIntact(String source) {
        UpstreamWorkflowDo row = workflow("project-" + source, source);
        if ("RELEASE".equals(source)) {
            db.update("INSERT INTO upstream_workflow_tag_only(project_id) VALUES (?)",
                row.getProjectId());
        }
        UpstreamCheckDto check = new UpstreamCheckDto(new UpstreamCandidateDto(source, "v8", "a".repeat(40)),
            "UNCHANGED",
            "2026-07-01",
            "https://github.com/team/app",
            null);
        EnqueuedRun first = queue.enqueueRun(row, check, null, null, "CRON");
        assertTrue(first.created());
        assertFalse(queue.enqueueRun(row, check, null, null, "CRON").created());
        release(2, "_amd64.spk");
        EnqueuedRun second = queue.enqueueRun(row, check, null, null, "CRON");
        assertTrue(second.created());
        assertNotEquals(first.run().getId(), second.run().getId());
        assertRelease(second.run(), 2);
        assertRevisionReason(second.run());
        assertRelease(runs.selectById(first.run().getId()), 1);
        assertFalse(queue.enqueueRun(row, check, null, null, "CRON").created());
        assertEquals("r1",
            snapshots
                .readSteps(row.getStepsJson())
                .getLast()
                .settings()
                .resource()
                .revisionId());
        release(3, "_arm64.spk");
        assertFalse(queue.enqueueRun(row, check, null, null, "CRON").created());
        assertRelease(queue
                .enqueueRun(row, check, "different-event", null, "MANUAL")
                .run(),
            2);
        assertRelease(runs.selectById(second.run().getId()), 2);
    }

    @Test
    void workspaceRespectsExplicitSchedulesAndOnlyFollowsSelectedRoots() {
        UpstreamWorkflowDo row = workflow("standalone", "WORKSPACE");
        UpstreamWorkflowEntryDto changes = entry("latest", true);
        UpstreamCheckDto check = queue.workspaceCheck(100);
        assertNotNull(scheduling.executionId(row, null, 100, true));
        assertNotNull(scheduling.executionId(row, entry("stable", true), 100, true));
        assertNotEquals(scheduling.executionId(row, entry("latest", false), 100, true),
            scheduling.executionId(row, entry("latest", false), 200, true));
        assertNull(scheduling.executionId(row, changes, 100, true));
        queue.enqueueRun(row, check, "manual", changes, "MANUAL");
        assertFalse(queue.enqueueRun(row, check, null, changes, "CRON").created());
        release(2, "_amd64.spk");
        EnqueuedRun cron = queue.enqueueRun(row, check, null, changes, "CRON");
        assertTrue(cron.created());
        assertRelease(cron.run(), 2);
        assertRevisionReason(cron.run());
        assertRelease(queue.enqueueRun(row, check, "manual", changes, "MANUAL").run(),
            1);
        assertFalse(queue.enqueueRun(row, check, null, changes, "CRON").created());
        release(3, "_arm64.spk");
        EnqueuedRun unrelated = queue.enqueueRun(row,
            check,
            "unrelated",
            entry("stable", false),
            "MANUAL");
        assertTrue(unrelated.created());
        assertRelease(unrelated.run(), 1);
    }

    @Test
    void renamingTheResourceDoesNotTriggerAnotherDownload() {
        UpstreamWorkflowDo row = workflow("renamed", "WORKSPACE");
        UpstreamWorkflowEntryDto changes = entry("latest", true);
        UpstreamCheckDto check = queue.workspaceCheck(200);
        EnqueuedRun first = queue.enqueueRun(row, check, null, changes, "CRON");
        db.update("""
            INSERT INTO spk_upstream_resource_revisions
              (id,resource_id,revision,name,type,location_json,archived,updated_at)
            SELECT 'renamed',resource_id,2,'New name',type,location_json,0,2
              FROM spk_upstream_resource_revisions WHERE id='r1'
            """);
        resourceMapper.recordCheck("renamed",
            "series-_amd64.spk",
            System.currentTimeMillis(),
            null);
        EnqueuedRun skipped = queue.enqueueRun(row,
            check,
            null,
            changes,
            "CRON");
        assertFalse(skipped.created());
        assertEquals(first.run().getId(), skipped.run().getId());
        UpstreamWorkflowRunDo manual = queue
            .enqueueRun(row, check, "new-event", changes, "MANUAL")
            .run();
        assertEquals("renamed",
            snapshots
                .readSteps(manual.getStepsJson())
                .getLast()
                .settings()
                .resource()
                .revisionId());
    }

    private void assertRevisionReason(UpstreamWorkflowRunDo run) {
        assertEquals("跟随资源修订变化",
            queries
                .history(run.getProjectId(), null, null, null, null, 1, 20)
                .items()
                .stream()
                .filter(summary -> summary.id().equals(run.getId()))
                .findFirst()
                .orElseThrow()
                .triggerReason());
    }

    private UpstreamWorkflowEntryDto entry(String root, boolean onChange) {
        return new UpstreamWorkflowEntryDto("check",
            "Check",
            Mode.CRON,
            true,
            List.of(root),
            onChange,
            null,
            null,
            null);
    }
}

package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.ReleaseTrackingMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.impl.WorkflowQueueing.EnqueuedRun;
import jakarta.annotation.Resource;
import java.nio.file.Path;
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

/** 只模拟上游响应，在真实项目检查、SQLite 运行队列和发布有效性查询间验证批次。 */
@SpringBootTest(properties = {
        "platform.admin-password=local-release-queue-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
    })
@Transactional
class ReleaseQueueTest {

    private static final String REPOSITORY = "https://github.com/example/demo";
    private static final String TAG = "v1.2.3";
    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private SqlSession sql;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private WorkflowQueueing queue;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private ReleaseTracking tracking;

    @Resource
    private ReleaseTrackingMapper releases;

    @Resource
    private DeliveryHealthMapper delivery;

    @MockitoBean
    private BuildPipelineMapper recipes;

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
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES ('p','Demo',?,'RELEASE','','main')
            """,
            REPOSITORY);
        db.update("""
            INSERT INTO upstream_workflows(project_id,scheduled,revision,steps_json)
            VALUES ('p',1,'flow',?)
            """,
            """
            [{"id":"source","kind":"RESOURCE","value":"GIT","after":[]},
             {"id":"build","kind":"BUILD_SPK","value":"recipe","versionFromTag":true,"after":["source"]},
             {"id":"verify","kind":"VERIFY_SPK","after":["build"]}]
            """);
        db.update("INSERT INTO upstream_workflow_tag_only(project_id) VALUES ('p')");
    }

    @Test
    void repeatedObservationAndRestorationKeepTheSuccessfulRun() {
        UpstreamCheckDto initial = check(TAG, A);
        String first = start(initial);
        finish(first, "SUCCEEDED");
        existing(first, check(TAG, A));
        UpstreamCheckDto older = check("v1.2.2", B);
        assertTrue(queue.withdrawn("p"));
        assertEquals(TAG, releases.find("p").highestRef());
        assertTrue(releases.stale(first));
        blocked(older);
        blocked(initial);
        blocked(check(null, null));
        assertFalse(delivery.held("p"));
        existing(first, check(TAG, A));
        assertFalse(queue.withdrawn("p"));
        assertFalse(releases.stale(first));
        assertEquals(1, count());
    }

    @Test
    void movingTagAndReturningToOldCommitEachStartOneFreshRun() {
        UpstreamCheckDto original = check(TAG, A);
        String first = start(original);
        finish(first, "SUCCEEDED");
        UpstreamCheckDto moved = check(TAG, B);
        blocked(original);
        String second = start(moved);
        assertTrue(releases.reissued(second));
        assertTrue(releases.stale(first));
        assertFalse(releases.stale(second));
        existing(second, check(TAG, B));
        finish(second, "FAILED");
        existing(second, check(TAG, B));
        finish(second, "SUCCEEDED");
        existing(second, check(TAG, B));
        String third = start(check(TAG, A));
        assertNotEquals(first, third);
        assertTrue(releases.reissued(third));
        assertTrue(releases.stale(first));
        assertTrue(releases.stale(second));
        assertFalse(releases.stale(third));
        blocked(moved);
        existing(third, check(TAG, A));
        assertEquals(3, count());
    }

    @Test
    void changingOnlyAttachmentContentRequeuesOnceAndSupersedesOldRun() {
        UpstreamAssetDto oldAsset = asset("a", "1");
        UpstreamAssetDto replacement = asset("b", "2");
        String first = start(check(TAG, A, oldAsset));
        finish(first, "SUCCEEDED");
        UpstreamCheckDto update = check(TAG, A, replacement);
        assertEquals("RELEASE_ASSETS_CHANGED", update.change());
        String second = start(update);
        assertTrue(releases.stale(first));
        assertTrue(releases.reissued(second));
        existing(second, check(TAG, A, replacement));
        finish(second, "SUCCEEDED");
        existing(second, check(TAG, A, replacement));
        String newer = start(check("v1.2.4", B));
        assertTrue(releases.stale(second));
        assertFalse(releases.stale(newer));
        assertFalse(releases.reissued(newer));
        assertEquals(3, count());
    }

    @Test
    void metadataChangeWithUnchangedDigestDoesNotBlockTheNextVersion() {
        String first = start(check(TAG, A, asset("a", "1")));
        finish(first, "SUCCEEDED");
        existing(first, check(TAG, A, asset("a", "2")));
        assertFalse(delivery.held("p"));
        start(check("v1.2.4", B));
        assertEquals(2, count());
    }

    @Test
    void upgradeSeedsHighestSuccessfulVersionDespiteAnOlderObservation() throws Exception {
        String first = start(check(TAG, A));
        finish(first, "SUCCEEDED");
        check("v1.2.2", B);
        // 模拟协议升级前已存在成功运行和较低观测，但尚无批次关联。
        db.update("DELETE FROM upstream_release_runs WHERE project_id='p'");
        db.update("DELETE FROM upstream_release_status WHERE project_id='p'");
        sql.clearCache();
        tracking.initialize();
        assertTrue(queue.withdrawn("p"));
        assertTrue(releases.stale(first));
        assertEquals(TAG, releases.find("p").highestRef());
        existing(first, check(TAG, A));
        String second = start(check(TAG, B));
        assertTrue(releases.stale(first));
        assertTrue(releases.reissued(second));
        assertFalse(releases.stale(second));
        tracking.initialize();
        existing(second, check(TAG, B));
        assertEquals(2, count());
    }

    private void sourceBuild(String command) {
        db.update("UPDATE upstream_workflows SET steps_json=replace(steps_json,'BUILD_SPK','BUILD_APPLICATION') WHERE project_id='p'");
        BuildPipelineStageDto stage = mock(BuildPipelineStageDto.class);
        when(stage.command()).thenReturn(command);
        when(recipes.findStages("recipe")).thenReturn(List.of(stage));
    }

    private UpstreamAssetDto extra() {
        return new UpstreamAssetDto("second.zip",
            4,
            "sha256:" + "c".repeat(64),
            REPOSITORY + "/second.zip",
            "2");
    }

    @Test
    void unrelatedNewFilesDoNotReplayASourceBuildOrChangeItsApproval() {
        sourceBuild("make");
        UpstreamAssetDto file = asset("a", "1");
        String first = start(check(TAG, A, file));
        finish(first, "SUCCEEDED");
        existing(first, check(TAG, A, file, extra()));
        assertFalse(delivery.held("p"));
        assertFalse(releases.stale(first));
        assertEquals("CURRENT", releases.find("p").status());
        String second = start(check(TAG, A, asset("b", "2"), extra()));
        assertTrue(releases.reissued(second));
    }

    @Test
    void newFilesAfterAnActualReissueKeepThatBatchAndItsEvidence() {
        sourceBuild("make");
        String first = start(check(TAG, A, asset("a", "1")));
        finish(first, "SUCCEEDED");
        String second = start(check(TAG, B, asset("a", "1")));
        finish(second, "SUCCEEDED");
        existing(second, check(TAG, B, asset("a", "1"), extra()));
        assertTrue(releases.reissued(second));
        assertFalse(releases.stale(second));
        assertTrue(releases.stale(first));
        assertEquals(2, count());
    }

    @Test
    void attachmentsSeenDuringWithdrawalCannotStandInForTheOriginalRelease() {
        sourceBuild("make");
        String first = start(check(TAG, A));
        finish(first, "SUCCEEDED");
        String second = start(check(TAG, B));
        finish(second, "SUCCEEDED");
        check(null, null);
        String third = start(check(TAG, B, extra()));
        assertFalse(queue.withdrawn("p"));
        assertTrue(releases.reissued(third));
    }

    @Test
    void explicitlyUsedAssetListsStillReactToAdditions() {
        sourceBuild("# sspks-release=archive");
        UpstreamAssetDto file = asset("a", "1");
        String first = start(check(TAG, A, file));
        finish(first, "SUCCEEDED");
        String second = start(check(TAG, A, file, extra()));
        assertTrue(releases.reissued(second));
    }

    @Test
    void upgradeReconcilesOnlyUnclaimedHistoricalAdditions() throws Exception {
        sourceBuild("make");
        UpstreamAssetDto file = asset("a", "1");
        String first = start(check(TAG, A, file));
        finish(first, "SUCCEEDED");
        check(TAG, A, file, extra());
        db.update("DELETE FROM upstream_release_runs WHERE project_id='p'");
        db.update("UPDATE upstream_release_status SET status='REISSUED',is_reissue=1 WHERE project_id='p'");
        sql.clearCache();
        tracking.initialize();
        assertFalse(releases.find("p").reissue());
        assertEquals("CURRENT", releases.find("p").status());
        existing(first, check(TAG, A, file, extra()));
        assertEquals(1, count());
    }

    private UpstreamAssetDto asset(String digest, String revision) {
        return new UpstreamAssetDto("app.zip",
            120,
            "sha256:" + digest.repeat(64),
            REPOSITORY + "/releases/download/" + TAG + "/app.zip",
            revision);
    }

    private UpstreamCheckDto check(String tag,
        String sha,
        UpstreamAssetDto... assets) {
        when(versions.preview(REPOSITORY, "RELEASE", "", "main")).thenReturn(new UpstreamCandidateDto("RELEASE", tag, sha, List.of(assets)));
        return projects.check("p");
    }

    private EnqueuedRun enqueue(UpstreamCheckDto checked) {
        return queue.enqueueRun(workflows.selectById("p"),
            checked,
            null,
            null,
            "CRON");
    }

    private String start(UpstreamCheckDto checked) {
        EnqueuedRun result = enqueue(checked);
        assertTrue(result.created());
        return result.run().getId();
    }

    private void existing(String id, UpstreamCheckDto checked) {
        EnqueuedRun result = enqueue(checked);
        assertFalse(result.created());
        assertEquals(id, result.run().getId());
    }

    private void blocked(UpstreamCheckDto checked) {
        UpstreamException failure = assertThrows(UpstreamException.class, () ->
            enqueue(checked));
        assertEquals(UpstreamErrorCode.WORKFLOW_CANDIDATE_HELD.getCode(),
            failure.getErrorCode());
    }

    private void finish(String id, String state) {
        assertEquals(1,
            db.update("UPDATE upstream_workflow_runs SET state=? WHERE id=?",
                state,
                id));
        sql.clearCache();
    }

    private int count() {
        return db.queryForObject("SELECT count(*) FROM upstream_workflow_runs WHERE project_id='p'",
            Integer.class);
    }
}

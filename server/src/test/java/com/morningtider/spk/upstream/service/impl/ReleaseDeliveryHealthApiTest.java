package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import jakarta.annotation.Resource;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在单连接内存库中核对版本状态、公开制品归属及通知入队。订阅与消息均在测试事务内回滚。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=release-monitor-test",
        "platform.upstream.workflow-runner.enabled=false",
        "SPK_WEBHOOK_URL=",
    })
@AutoConfigureMockMvc
@WithMockUser(roles = "ADMIN")
@Transactional
class ReleaseDeliveryHealthApiTest {

    private static final String DELIVERY =
        "/api/admin/platform/monitor/delivery";
    private static final String REPOSITORY =
        "https://example.org/group/library.git";
    private static final String HASH = "a".repeat(64);

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("platform.storage", storage::toString);
    }

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private SqlSession session;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper json;

    @Resource
    private ReleaseTracking tracking;

    @Resource
    private UpstreamProjectMapper projects;

    @Test
    void reportsOnlyVersionSourcesAndCurrentlyPublishedOutputs() throws Exception {
        project("alpha", "RELEASE");
        project("beta", "LATEST_TAG");
        project("gamma", "TAG");
        project("delta", "BRANCH");
        run("alpha", "old", "SUCCEEDED", 1, "old-spk");
        run("alpha", "matrix", "SUCCEEDED", 2, null);
        run("beta", "test", "SUCCEEDED", 3, "preview");
        artifact("old-spk", "1.4-9", "PUBLISHED");
        artifact("new-spk", "1.4-10", "PUBLISHED");
        artifact("preview", "1.5-1", "APPROVED");
        artifact("invalid", "1.6-1", "PUBLISHED");
        jdbc.update("INSERT INTO upstream_publication_receipts VALUES('matrix','publish','new-spk',?),('matrix','publish','invalid',?)",
            HASH,
            "b".repeat(64));
        mvc.perform(get(DELIVERY).with(user("member").roles("USER"))).andExpect(status().isForbidden());
        JsonNode versions = versions();
        assertEquals(3, versions.size());
        JsonNode release = find(versions, "alpha");
        assertEquals("1.4-10", release.path("publishedVersion").asText());
        JsonNode fixed = find(versions, "gamma");
        assertEquals("UNKNOWN", fixed.path("status").asText());
        assertFalse(fixed.path("reason").asText().isBlank());
        assertTrue(fixed.path("checkedAt").isNull());
        assertTrue(fixed.path("currentRef").isNull());
        assertTrue(fixed.path("highestRef").isNull());
        assertTrue(find(versions, "beta").path("publishedVersion").isNull());
        jdbc.update("UPDATE spk_artifacts SET state='WITHDRAWN' WHERE id='new-spk'");
        assertEquals("1.4-9",
            find(versions(), "alpha").path("publishedVersion").asText());
        jdbc.update("UPDATE upstream_projects SET repository='https://example.org/new/repository.git' WHERE id='alpha'");
        assertTrue(find(versions(), "alpha").path("publishedVersion").isNull());
    }

    @Test
    void comparesIndependentReferencesAndOnlyReportsTheCurrentReissue() throws Exception {
        project("package", "RELEASE");
        project("tools", "LATEST_TAG");
        jdbc.update("""
            INSERT INTO upstream_release_status(project_id,current_ref,highest_ref,identity_key,generation,is_reissue,status,reason,checked_at)
            VALUES('package','v2.9','v2.10','key1','original',0,'WITHDRAWN','上游已撤回较高版本。',123456),
                  ('tools','sdk-8','sdk-8','key2','new',1,'REISSUED','上游重新发布了此标签。',234567)
            """);
        run("tools", "old", "SUCCEEDED", 1, null);
        run("tools", "current", "QUEUED", 2, null);
        run("tools", "cancelled", "FAILED", 3, null);
        run("tools", "stale", "FAILED", 4, null);
        jdbc.update("""
            INSERT INTO upstream_release_runs(run_id,project_id,is_reissue,identity_key,generation)
            VALUES('old','tools',1,'key2','new'),('current','tools',1,'key2','new'),
                  ('cancelled','tools',1,'key2','new'),('stale','tools',1,'key2','previous')
            """);
        jdbc.update("INSERT INTO upstream_workflow_cancellations(run_id,root_id,actor,requested_at) VALUES('cancelled','cancelled','actor',5)");
        JsonNode rows = versions();
        JsonNode older = find(rows, "package");
        assertEquals("v2.9", older.path("currentRef").asText());
        assertEquals("v2.10", older.path("highestRef").asText());
        assertEquals(123456, older.path("checkedAt").asLong());
        assertEquals("WITHDRAWN", older.path("status").asText());
        assertEquals("上游已撤回较高版本。", older.path("reason").asText());
        assertEquals("VERIFYING", find(rows, "tools").path("status").asText());
        jdbc.update("UPDATE upstream_workflow_runs SET state='FAILED' WHERE id='current'");
        assertEquals("FAILED",
            find(versions(), "tools").path("status").asText());
        jdbc.update("UPDATE upstream_workflow_runs SET state='SUCCEEDED' WHERE id='current'");
        JsonNode complete = find(versions(), "tools");
        assertEquals("REISSUED", complete.path("status").asText());
        assertTrue(complete.path("reason").asText().contains("已完成"));
        assertTrue(complete.path("publishedVersion").isNull());
        jdbc.update("INSERT INTO upstream_candidate_holds VALUES('tools','review','COMMIT_CHANGED','sdk-8','1','sdk-8','2',123)");
        assertEquals("REVIEW",
            find(versions(), "tools").path("status").asText());
    }

    @Test
    void recoversHistoryWithoutSendingOldNotifications() throws Exception {
        project("history", "RELEASE");
        run("history", "published", "SUCCEEDED", 1, "archive");
        run("history", "failed", "FAILED", 2, null);
        artifact("archive", "2.10-3", "PUBLISHED");
        jdbc.update("""
            UPDATE upstream_workflow_runs SET candidate_json=json_set(candidate_json,
                '$.candidate',json_object('source','RELEASE','ref',CASE WHEN id='published' THEN 'v2.10' ELSE 'v2.11' END,'commitSha',?))
            WHERE project_id='history'
            """,
            "a".repeat(40));
        jdbc.update("INSERT INTO upstream_observations VALUES('history',?,'RELEASE','v2.9',?,'2026-01-01T00:00:00Z')",
            String.join("\n", REPOSITORY, "RELEASE", "v", ""),
            "b".repeat(40));
        tracking.initialize();
        tracking.initialize();
        JsonNode row = find(versions(), "history");
        assertEquals("v2.9", row.path("currentRef").asText());
        assertEquals("v2.10", row.path("highestRef").asText());
        assertEquals("2.10-3", row.path("publishedVersion").asText());
        assertEquals("WITHDRAWN", row.path("status").asText());
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_platform_events WHERE subject_id='history'",
                Integer.class));
    }

    @Test
    void releaseEventsAreVisibleAndOnlyQueueSubscribedNotifications() throws Exception {
        project("sample", "RELEASE");
        jdbc.update("""
            INSERT INTO spk_webhook_channels(id,name,url,categories,enabled) VALUES
            ('enabled','接收上游事件','https://example.invalid/a','OPERATIONS,UPSTREAM',1),
            ('other','只接收套件事件','https://example.invalid/b','PACKAGE',1),
            ('off','停用','https://example.invalid/c','UPSTREAM',0)
            """);
        Set<String> outcomes = Set.of("WITHDRAWN",
            "RESTORED",
            "REISSUED",
            "RECOVERED");
        UpstreamProjectDo project = projects.selectById("sample");
        UpstreamCandidateDto stable = new UpstreamCandidateDto("RELEASE",
            "v1.5",
            "a".repeat(40));
        UpstreamCandidateDto previous = new UpstreamCandidateDto("RELEASE",
            "v1.4",
            "b".repeat(40));
        UpstreamCandidateDto replacement = new UpstreamCandidateDto("RELEASE",
            "v1.5",
            "c".repeat(40));
        UpstreamCandidateDto next = new UpstreamCandidateDto("RELEASE",
            "v1.6",
            "d".repeat(40));
        for (UpstreamCandidateDto candidate : List.of(stable,
            previous,
            stable,
            replacement,
            previous,
            next)) {
            tracking.observe(project, candidate);
            tracking.observe(project, candidate);
        }
        Set<String> visible = new HashSet<>();
        for (JsonNode event : read("/api/admin/platform/events?category=UPSTREAM")) {
            if ("项目 sample".equals(event.path("subject").asText())) {
                visible.add(event.path("outcome").asText());
            }
        }
        assertEquals(outcomes, visible);
        List<String> queued = jdbc.queryForList("""
            SELECT json_extract(payload,'$.outcome') FROM spk_webhook_deliveries
            WHERE event_id LIKE 'enabled:%' AND category='UPSTREAM' AND state='PENDING' AND attempts=0 ORDER BY rowid
            """,
            String.class);
        assertEquals(List.of("WITHDRAWN",
                "RESTORED",
                "REISSUED",
                "WITHDRAWN",
                "RECOVERED"),
            queued);
        assertEquals(5,
            jdbc.queryForObject("SELECT count(*) FROM spk_webhook_deliveries",
                Integer.class));
        TestTransaction.flagForRollback();
        TestTransaction.end();
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_webhook_deliveries",
                Integer.class));
        assertEquals(0,
            jdbc.queryForObject("SELECT count(*) FROM spk_platform_events WHERE subject_id='sample'",
                Integer.class));
    }

    private void project(String id, String source) {
        jdbc.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES(?,?,?,?,'v','')",
            id,
            "项目 " + id,
            REPOSITORY,
            source);
    }

    private void run(String project,
        String id,
        String state,
        int createdAt,
        String artifact) {
        jdbc.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,artifact_id,created_at,available_at)
            VALUES(?,?,'rev','[]',json_object('repository',?),?,0,?,?,0)
            """,
            id,
            project,
            REPOSITORY,
            state,
            artifact,
            createdAt);
    }

    private void artifact(String id, String version, String state) {
        jdbc.update("""
            INSERT INTO spk_artifacts(id,package_id,version,arch,display_name,sha256,size_bytes,state,created_at)
            VALUES(?,'bundle',?,'x86_64','Bundle',?,123,?,'2026-01-01T00:00:00Z')
            """,
            id,
            version,
            HASH,
            state);
    }

    private JsonNode find(JsonNode versions, String project) {
        for (JsonNode row : versions) {
            if (project.equals(row.path("project").asText())) return row;
        }
        throw new AssertionError("未找到版本记录 " + project);
    }

    private JsonNode versions() throws Exception {
        // JDBC 直接改写样本后，模拟下次 HTTP 请求使用的新会话。
        session.clearCache();
        JsonNode rows = read(DELIVERY).path("snapshot").path("versions");
        assertTrue(rows.isArray());
        assertFalse(rows.toString().contains(REPOSITORY));
        return rows;
    }

    private JsonNode read(String path) throws Exception {
        return json
            .readTree(mvc
                    .perform(get(path))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }
}

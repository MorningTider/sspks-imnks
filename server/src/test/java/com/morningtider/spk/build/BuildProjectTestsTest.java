package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import java.time.Instant;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 项目测试只认对应修订和当前尝试的阶段记录。 */
@SpringBootTest(properties = {
        "platform.admin-password=isolated-test-admin",
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@AutoConfigureMockMvc
@Transactional
@WithMockUser(roles = "ADMIN")
class BuildProjectTestsTest {

    @Resource
    private JdbcTemplate db;

    @Resource
    private MockMvc mvc;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private SqlSession sql;

    private void project(String id, int tests) {
        String url = "https://example.org/demo/" + id;
        db.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES(?,?,?,'BRANCH','main','main')",
            id,
            id,
            url);
        db.update("""
            INSERT INTO spk_build_pipeline_revisions(id,project_id,template,image,work_directory,artifact_path,package_info,service_script,schema_version)
            VALUES(?,?,'application','image','.','dist','','',20)
            """,
            id,
            id);
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES(?,?,?,'BRANCH','main',?,'image','SUCCEEDED','2026-01-01T12:00:00Z',?)
            """,
            id,
            id,
            url,
            "a".repeat(40),
            id);
        for (int i = 0; i <= tests; i++) {
            db.update("""
                INSERT INTO spk_build_pipeline_stages(revision_id,position,name,image,work_directory,command,artifact_path,executor)
                VALUES(?,?,?,'image','.','echo ignored',?,'shell')
                """,
                id,
                i,
                "step-" + i,
                i == 0 ? "dist" : "");
        }
    }

    private JsonNode read(String id) throws Exception {
        return progress(id).path("projectTests");
    }

    private JsonNode progress(String id) throws Exception {
        sql.clearCache();
        return mapper
            .readTree(mvc
                    .perform(get("/api/admin/builds/" + id + "/progress"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .path("data");
    }

    private void attempt(String id,
        String number,
        boolean passed,
        String... phases) {
        db.update("UPDATE spk_build_tasks SET state=? WHERE id=?",
            passed ? "SUCCEEDED" : "FAILED",
            id);
        int i = 0;
        for (String phase : phases) {
            db.update("INSERT INTO spk_build_attempt_phases VALUES(?,?,?,?,?,'2026-01-01T12:00:01Z')",
                number,
                id,
                i,
                phase,
                ++i);
        }
        db.update("INSERT INTO spk_build_attempt_phases VALUES(?,?,-1,?,10,'2026-01-01T12:00:01Z')",
            number,
            id,
            passed ? "attempt-succeeded" : "attempt-failed");
    }

    @Test
    void distinguishesFailedTestsFromAStaleMountFailureOnTheHttpApi() throws Exception {
        project("processor", 1);
        attempt("processor",
            "tool",
            false,
            "claimed",
            "custom-stage-1",
            "custom-stage-2");
        db.update("UPDATE spk_build_tasks SET lease_id='first' WHERE id='processor'");
        db.update("INSERT INTO spk_build_failures VALUES('processor','first','custom-stage-2')");
        db.update("INSERT INTO spk_build_attempt_logs VALUES('processor','tool','mounts denied /private/path')");
        JsonNode observed = progress("processor");
        assertEquals("FAILED",
            observed.at("/projectTests/current/status").asText());
        assertTrue(observed
                .path("failureReason")
                .asText()
                .startsWith("构建步骤 2，Docker 挂载失败"));
        db.update("UPDATE spk_build_tasks SET lease_id='second' WHERE id='processor'");
        db.update("UPDATE spk_build_failures SET lease_id='second' WHERE task_id='processor'");
        db.update("INSERT INTO spk_build_attempt_claims VALUES('second','processor',?,0)",
            Instant.parse("2026-01-01T12:00:02Z").toEpochMilli());
        JsonNode retry = progress("processor");
        assertEquals("UNCONFIRMED",
            retry.at("/projectTests/current/status").asText());
        assertTrue(retry.path("failureReason").asText().contains("命令执行失败"));
    }

    @Test
    void successfulCompilationDoesNotProveTesting() throws Exception {
        project("client", 0);
        attempt("client",
            "a",
            true,
            "claimed",
            "custom-stage-1",
            "validate-spk");
        assertEquals("NOT_CONFIGURED",
            read("client").at("/current/status").asText());
        project("tool", 2);
        attempt("tool",
            "b",
            true,
            "claimed",
            "custom-stage-1",
            "custom-stage-2",
            "upload-archive");
        JsonNode result = read("tool");
        assertEquals("UNCONFIRMED", result.at("/current/status").asText());
        assertEquals(1, result.at("/current/passed").asInt());
        assertEquals(2, result.path("stages").size());
    }

    @Test
    void unreportedRetryCannotReusePassingTestResult() throws Exception {
        project("service", 1);
        attempt("service",
            "old",
            true,
            "claimed",
            "custom-stage-1",
            "custom-stage-2",
            "upload-archive");
        long now = System.currentTimeMillis();
        db.update("UPDATE spk_build_tasks SET state='RUNNING',lease_id='next',lease_until=? WHERE id='service'",
            now + 120000);
        db.update("INSERT INTO spk_build_attempt_claims VALUES('next','service',?,0)",
            now);
        db.update("INSERT INTO spk_build_heartbeats VALUES('service','next',?,?)",
            now + 120000,
            now);
        db.update("INSERT INTO spk_build_live_output VALUES('service','next','custom-stage-2',NULL)");
        assertEquals("RUNNING", read("service").at("/current/status").asText());
        db.update("UPDATE spk_build_tasks SET state='SUCCEEDED' WHERE id='service'");
        JsonNode result = read("service");
        assertEquals("UNCONFIRMED", result.at("/current/status").asText());
        assertEquals("PASSED", result.at("/attempts/old/status").asText());
    }

    @Test
    void projectTestsRemainDistinctAcrossRetriesAndPackaging() throws Exception {
        project("tool", 1);
        attempt("tool", "first", false, "claimed", "custom-stage-1");
        assertEquals("SKIPPED", read("tool").at("/current/status").asText());
        attempt("tool",
            "second",
            false,
            "claimed",
            "custom-stage-1",
            "custom-stage-2");
        assertEquals("FAILED", read("tool").at("/current/status").asText());
        db.update("UPDATE spk_build_tasks SET state='QUEUED' WHERE id='tool'");
        assertEquals("PENDING", read("tool").at("/current/status").asText());
        attempt("tool",
            "third",
            false,
            "claimed",
            "custom-stage-1",
            "custom-stage-2",
            "upload-archive");
        JsonNode result = read("tool");
        assertEquals("PASSED", result.at("/current/status").asText());
        assertEquals("FAILED", result.at("/attempts/second/status").asText());
        assertEquals("SKIPPED", result.at("/attempts/first/status").asText());
        db.update("INSERT INTO spk_build_task_archives (task_id,input_name,sha256) VALUES('tool','@application-input',?)",
            "a".repeat(64));
        assertEquals("SKIPPED", read("tool").at("/current/status").asText());
    }
}

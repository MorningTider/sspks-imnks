package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 验证快照来源隔离、老任务兼容及历史尝试归属。 */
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
class ProjectEnvironmentTest {

    private static final String API = "/api/admin/toolchains/tasks/";
    private static final String CLIENT = "sha256:" + "a".repeat(64);
    private static final String BASE = "python:3.12@sha256:" + "b".repeat(64);
    private static final String COMMIT = "c".repeat(40);

    @Resource
    private JdbcTemplate db;

    @Resource
    private MockMvc mvc;

    @Resource
    private SqlSession sql;

    @Resource
    private ObjectMapper mapper;

    private void project(String id, String directory, String executor) {
        String url = "https://github.com/org/" + id;
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch)
            VALUES(?,?,?,'BRANCH','main','main')
            """,
            id,
            id,
            url);
        db.update("""
            INSERT INTO spk_build_pipeline_revisions(id,project_id,template,image,work_directory,artifact_path,package_info,service_script,schema_version)
            VALUES(?,?,'application',?,?,'dist','','',20)
            """,
            id,
            id,
            CLIENT,
            directory);
        db.update("""
            INSERT INTO spk_build_pipeline_stages(revision_id,position,name,image,work_directory,command,artifact_path,executor)
            VALUES(?,0,'compile',?,?,'private command','dist',?)
            """,
            id,
            CLIENT,
            directory,
            executor);
        db.update("""
            INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at,pipeline_revision_id)
            VALUES(?,?,?,'BRANCH','main',?,?,'SUCCEEDED','2026-01-01T12:00:00Z',?)
            """,
            id,
            id,
            url,
            COMMIT,
            CLIENT,
            id);
    }

    private JsonNode read(String id) throws Exception {
        return mapper
            .readTree(mvc
                    .perform(get(API + id))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .required("data");
    }

    private void phase(String attempt) {
        db.update("""
            INSERT INTO spk_build_attempt_phases(attempt_id,task_id,position,stage,elapsed_millis,finished_at)
            VALUES(?,'client',0,'custom-stage-1',20,'2026-01-01T12:00:00Z'),
                  (?,'client',-1,'attempt-succeeded',30,'2026-01-01T12:00:00Z')
            """,
            attempt,
            attempt);
    }

    @Test
    void managedCompilerEvidenceIncludesAnIsolatedMajorVersionOnlyWhenItMatchesThePin() throws Exception {
        project("client", ".", "shell");
        db.update("UPDATE spk_build_pipeline_revisions SET schema_version=17 WHERE id='client'");
        db.update("INSERT INTO spk_build_stage_toolchains VALUES('client',0,'preset:custom:compiler:long','linux/amd64;compiler=21')");
        phase("a1");
        db.update("INSERT INTO spk_build_attempt_logs VALUES('client','a1',?)",
            "SPK build stage report a1\n" +
                """
                {"phaseOutputs":{"custom-stage-1":"Verified compiler 210\\nVerified compiler 21 rc\\nVerified other 21\\nVerified compiler 21"},"phaseImages":{}}
                """);
        JsonNode versions = read("client").at("/steps/0/versions");
        assertEquals("21", versions.path("compiler").asText());
        assertEquals(1, versions.size());
    }

    @Test
    void separatesClientContainerFromDeclarationsAndOnlyUsesMatchingAttempt() throws Exception {
        project("client", "services/backend", "shell");
        db.update("INSERT INTO spk_build_stage_buildkit VALUES('client',0)");
        db.update("INSERT INTO spk_build_stage_toolchains VALUES('client',0,'buildkit','linux/amd64;bash=5;docker=28;buildx=0.20')");
        db.update("""
            INSERT INTO upstream_analysis_reports(project_id,repository,commit_sha,attempted_at,report_json)
            SELECT id,repository,commit_sha,1,? FROM spk_build_tasks
            """,
            """
            {"commitSha":"%s","analysisTruncated":false,"buildLocations":[
              {"workDirectory":"services/backend","templates":["python"],"tools":[
                {"tool":"python","constraint":">=3.11","evidence":"pyproject.toml"}]}]}
            """.formatted(COMMIT));
        phase("a1");
        db.update("INSERT INTO spk_build_attempt_logs VALUES('client','a1',?)",
            "SPK build stage report a1\n" +
                """
                {"phaseOutputs":{"prepare-toolchain":"Dockerfile: pinned base %s\\nDockerfile: dynamic or unpinned base, no digest inferred.\\nprivate payload",
                "custom-stage-1":"Verified docker 28.0.1\\nVerified python 3.33.3\\nDockerfile: pinned base %s"},
                "phaseImages":{"custom-stage-1":{"actualImageId":"%s","actualImagePlatform":"linux/amd64"}}}
                """.formatted(BASE, "other:1@" + CLIENT, CLIENT));
        JsonNode pin = mapper
            .readTree(mvc
                    .perform(get("/api/admin/toolchains"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray())
            .at("/data/locks/0");
        assertEquals("client", pin.path("projectId").asText());
        assertEquals("client", pin.path("projectName").asText());
        assertEquals("services/backend", pin.path("workDirectory").asText());
        JsonNode result = read("client");
        assertEquals(">=3.11",
            result.at("/locations/0/tools/0/constraint").asText());
        assertEquals("buildkit-shell", result.at("/steps/0/executor").asText());
        assertEquals(CLIENT, result.at("/steps/0/actualImageId").asText());
        assertEquals("28.0.1", result.at("/steps/0/versions/docker").asText());
        assertFalse(result.at("/steps/0/versions").has("python"));
        assertEquals(BASE, result.at("/bases/0").asText());
        assertEquals(1, result.path("bases").size());
        assertTrue(result.path("dynamicBase").asBoolean());
        assertFalse(result.toString().contains("private"));
        db.update("UPDATE upstream_analysis_reports SET commit_sha=?",
            "d".repeat(40));
        phase("a2");
        // JDBC 写入绕过了测试事务的 MyBatis 一级缓存。
        sql.clearCache();
        JsonNode next = read("client");
        assertFalse(next.path("analysisAvailable").asBoolean());
        assertEquals(0, next.path("locations").size());
        assertEquals("a2", next.path("attemptId").asText());
        assertTrue(next.at("/steps/0/actualImageId").isNull());
        assertTrue(next.path("bases").isEmpty());
    }

    @Test
    void manualTaskDoesNotInheritOtherProjectsEnvironment() throws Exception {
        project("manual", ".", "python");
        JsonNode result = read("manual");
        assertEquals(CLIENT, result.at("/steps/0/image").asText());
        assertEquals("python", result.at("/steps/0/executor").asText());
        assertTrue(result.at("/steps/0/template").isNull());
        assertTrue(result.at("/steps/0/actualImageId").isNull());
        assertFalse(result.path("analysisAvailable").asBoolean());
        mvc.perform(get(API + "missing")).andExpect(status().isNotFound());
    }

    @Test
    void distinguishesLegacyBuiltInAndPackagingOnlyTasks() throws Exception {
        project("builtin", ".", "python");
        project("old", ".", "python");
        project("packaging", ".", "python");
        db.update("UPDATE spk_build_tasks SET pipeline_revision_id=NULL WHERE id='builtin'");
        db.update("UPDATE spk_build_pipeline_revisions SET schema_version=3 WHERE id='old'");
        db.update("INSERT INTO spk_build_task_archives VALUES('packaging','@application-input',?)",
            "9".repeat(64));
        assertEquals(CLIENT, read("builtin").at("/steps/0/image").asText());
        assertEquals(2, read("old").path("steps").size());
        JsonNode packaging = read("packaging");
        assertTrue(packaging.path("packageOnly").asBoolean());
        assertTrue(packaging.path("steps").isEmpty());
    }

    @Test
    @WithMockUser(roles = "USER")
    void ordinaryUserCannotInspectTaskEvidence() throws Exception {
        mvc.perform(get(API + "unknown")).andExpect(status().isForbidden());
    }
}

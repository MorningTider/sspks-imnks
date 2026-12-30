package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto.ImageEvidence;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.support.BuildEnvironmentEvidence;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:sqlite::memory:",
        "spring.datasource.hikari.maximum-pool-size=1",
        "platform.admin-password=environment-fixture",
        "SPK_BUILD_IMAGE_REGISTRIES=registry.example",
        "platform.upstream.workflow-runner.enabled=false",
    })
@AutoConfigureMockMvc
@Transactional
class BuildEnvironmentTest {

    private static final String IMAGE = "sha256:" + "b".repeat(64);
    private static final String SPARE = "sha256:" + "e".repeat(64);
    private static final String CUSTOM = "sha256:" + "a".repeat(64);
    private static final BuildEnvironmentPlan PLAN = new BuildEnvironmentPlan(1,
        true,
        IMAGE,
        List.of(SPARE),
        true);
    private static final String FIRST =
        "Environment selection: 1 DIRECT " + SPARE + " " + SPARE;
    private static final String SECOND =
        "Environment selection: 2 COMPOSED " + CUSTOM + " " + SPARE;

    @Resource
    private BuildEnvironmentService service;

    @Resource
    private JdbcTemplate db;

    @Resource
    private MockMvc mvc;

    private void project(String id) {
        db.update("INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch) VALUES (?, ?, '', 'WORKSPACE','','')",
            id,
            id);
    }

    private BuildPipelineStageDto step(String key,
        String image,
        String template) {
        return new BuildPipelineStageDto(key,
            image,
            ".",
            "echo test",
            "dist",
            "shell",
            key,
            List.of(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            template,
            "linux/amd64;bash=5.2");
    }

    private BuildAttemptLogDetailDto evidence(String selections,
        String first,
        String second) {
        return new BuildAttemptLogDetailDto("attempt",
            "",
            Map.of("prepare-toolchain", selections),
            Map.of("custom-stage-1",
                new ImageEvidence(first, "linux/amd64"),
                "custom-stage-2",
                new ImageEvidence(second, "linux/amd64")),
            false);
    }

    private boolean accepts(BuildEnvironmentPlan plan,
        BuildAttemptLogDetailDto evidence,
        String actual) {
        return BuildEnvironmentEvidence.permits(plan,
            List.of(step("prepare", IMAGE, "script"),
                step("package", IMAGE, "script")),
            "package",
            evidence,
            actual,
            IMAGE);
    }

    @Test
    void checksEveryStepEvenWhenThePackageStillUsesItsApprovedImage() {
        assertTrue(accepts(PLAN, evidence("", IMAGE, IMAGE), IMAGE));
        assertTrue(accepts(PLAN, evidence(FIRST, SPARE, IMAGE), IMAGE));
        assertFalse(accepts(PLAN, evidence("", SPARE, IMAGE), IMAGE));
        assertFalse(accepts(PLAN, evidence(FIRST, CUSTOM, IMAGE), IMAGE));
        assertFalse(accepts(PLAN,
                evidence(FIRST.replace(SPARE, CUSTOM), CUSTOM, IMAGE),
                IMAGE));
        assertFalse(accepts(PLAN, evidence(FIRST + "\n" + FIRST, SPARE, IMAGE), IMAGE));
        assertFalse(accepts(PLAN, evidence(FIRST, IMAGE, IMAGE), IMAGE));
        assertFalse(accepts(PLAN,
                evidence(FIRST.replace("1 DIRECT", "3 DIRECT"), IMAGE, IMAGE),
                IMAGE));
        assertFalse(accepts(PLAN, evidence("", IMAGE, IMAGE), null));
        assertFalse(accepts(PLAN, null, IMAGE));
        assertFalse(accepts(PLAN,
                new BuildAttemptLogDetailDto("attempt",
                    "",
                    Map.of(),
                    Map.of("custom-stage-2",
                        new ImageEvidence(IMAGE, "linux/amd64")),
                    false),
                IMAGE));
    }

    @Test
    void unrelatedPackageImageCannotBeSubstitutedByTheFirstStepsPlan() {
        List<BuildPipelineStageDto> stages = List.of(step("prepare", IMAGE, "script"),
            step("package", CUSTOM, "script"));
        assertTrue(BuildEnvironmentEvidence.permits(PLAN,
                stages,
                "package",
                evidence(FIRST, SPARE, CUSTOM),
                CUSTOM,
                CUSTOM));
        assertFalse(BuildEnvironmentEvidence.permits(PLAN,
                stages,
                "package",
                evidence(FIRST, SPARE, SPARE),
                SPARE,
                CUSTOM));
        assertFalse(BuildEnvironmentEvidence.permits(PLAN,
                stages,
                "package",
                evidence(FIRST + "\n" + FIRST.replace("1 DIRECT", "2 DIRECT"),
                    SPARE,
                    SPARE),
                SPARE,
                CUSTOM));
    }

    @Test
    void validatesComposedPackageAndRejectsSourcesOutsideTheFrozenPolicy() {
        String selections = FIRST + "\n" + SECOND;
        BuildAttemptLogDetailDto proof = evidence(selections, SPARE, CUSTOM);
        assertTrue(accepts(PLAN, proof, CUSTOM));
        assertFalse(accepts(PLAN, proof, IMAGE));
        assertFalse(accepts(new BuildEnvironmentPlan(1, true, IMAGE, List.of(SPARE), false),
                proof,
                CUSTOM));
        assertFalse(accepts(PLAN, evidence(SECOND + "," + IMAGE, IMAGE, CUSTOM), CUSTOM));
        assertFalse(accepts(PLAN, evidence(SECOND + "," + SPARE, IMAGE, CUSTOM), CUSTOM));
        assertFalse(accepts(PLAN,
                evidence(SECOND.replace(CUSTOM, SPARE), IMAGE, SPARE),
                SPARE));
        assertFalse(accepts(PLAN,
                evidence(SECOND.replace(CUSTOM, IMAGE), IMAGE, IMAGE),
                IMAGE));
        assertFalse(BuildEnvironmentEvidence.permits(PLAN,
                List.of(step("prepare", IMAGE, null),
                    step("package", IMAGE, "script")),
                "package",
                proof,
                CUSTOM,
                IMAGE));
        assertFalse(BuildEnvironmentEvidence.permits(PLAN,
                List.of(step("prepare", CUSTOM, "script"),
                    step("package", IMAGE, "script")),
                "package",
                proof,
                CUSTOM,
                IMAGE));
    }

    @Test
    void onlyAnAdministratorCanAuthorizeExactImages() throws Exception {
        project("alpha");
        String url = "/api/admin/toolchains/projects/alpha/environment";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.enabled").value(false));
        String body = """
        {"revision":0,"enabled":true,"generate":true,"baseImage":"%s","candidates":["%s"]}
        """.formatted(IMAGE, SPARE);
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.replace(SPARE, "node:latest"))).andExpect(status().isBadRequest());
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(put(url)
                .with(csrf())
                .with(user("admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isConflict());
    }

    @Test
    void projectSpecificSnapshotAndRevocation() {
        project("beta");
        project("gamma");
        BuildEnvironmentPlan approved = service.save("beta",
            new BuildEnvironmentPlan(0, true, IMAGE, List.of(SPARE), true),
            "admin");
        assertFalse(service.read("gamma").enabled());
        assertEquals(1, approved.revision());
        db.update("INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at) VALUES('work','beta','','WORKSPACE','','',?,'QUEUED','now')",
            IMAGE);
        service.freeze("work", approved);
        assertEquals(approved, service.forTask("work"));
        assertNull(service.forTask("older"));
        assertThrows(BuildException.class, () ->
            service.save("beta",
                new BuildEnvironmentPlan(1, true, IMAGE, List.of(IMAGE), true),
                "admin"));
        service.save("beta",
            new BuildEnvironmentPlan(1, false, IMAGE, List.of(SPARE), false),
            "admin");
        assertFalse(service.read("beta").enabled());
        assertEquals(approved, service.forTask("work"));
    }

    @Test
    void preparationEventsShowVersionConflictAndRecoveryWithoutEchoingArbitraryLogText() {
        List<String> events = BuildEnvironmentEvidence.events("""
            Environment mismatch: 1 node 22.14.0 >=28 <29
            Environment mismatch: 1 node missing private-text
            Environment recovery: restored exact digest.
            Environment recovery: skipped backup due to disk reserve or capacity limit.
            """,
            null);
        assertEquals(List.of("步骤 1 · node 实测 22.14.0，要求 >=28 <29",
                "已按原始摘要恢复镜像",
                "磁盘余量或备份额度不足，已跳过本次备份"),
            events);
    }

    @Test
    void catalogRequiresApprovedPinsAndIsFrozenPerTask() {
        project("delta");
        String source =
            "registry.example/tools/runner@sha256:" + "f".repeat(64);
        BuildEnvironmentPlan.Catalog catalog = new BuildEnvironmentPlan.Catalog(Map.of(SPARE, source),
            Map.of("lib:libxml-2.0",
                ">=2",
                "tool:crystal",
                "1.9",
                "python",
                ">= 13.8"),
            true);
        BuildEnvironmentPlan approved = service.save("delta",
            new BuildEnvironmentPlan(0,
                true,
                IMAGE,
                List.of(SPARE),
                true,
                catalog),
            "admin");
        assertEquals(catalog, approved.catalog());
        db.update("INSERT INTO spk_build_tasks(id,project_id,repository,source,ref_name,commit_sha,image,state,queued_at) VALUES('frozen','delta','','WORKSPACE','','',?,'QUEUED','now')",
            IMAGE);
        service.freeze("frozen", approved);
        service.save("delta",
            new BuildEnvironmentPlan(1, false, IMAGE, List.of(SPARE), false),
            "admin");
        assertEquals(approved, service.forTask("frozen"));
        for (BuildEnvironmentPlan.Catalog invalid : List.of(new BuildEnvironmentPlan.Catalog(Map.of(CUSTOM, source),
                Map.of(),
                false),
            new BuildEnvironmentPlan.Catalog(Map.of(SPARE,
                    source.replace("registry.example", "other.example")),
                Map.of(),
                false),
            new BuildEnvironmentPlan.Catalog(Map.of(SPARE, "registry.example/node:latest"),
                Map.of(),
                false),
            new BuildEnvironmentPlan.Catalog(Map.of(),
                Map.of("lib:bad;id", "*"),
                false),
            new BuildEnvironmentPlan.Catalog(Map.of(),
                Map.of("node", "$(echo)"),
                false))) {
            assertThrows(BuildException.class, () ->
                service.save("delta",
                    new BuildEnvironmentPlan(2,
                        true,
                        IMAGE,
                        List.of(SPARE),
                        true,
                        invalid),
                    "admin"));
        }
    }

    @Test
    void requiresFrozenDigestAndCompletedTrialForAutomaticSelection() {
        var release = new BuildEnvironmentPlan.Release("python",
            "3.13.2",
            "3.13.2",
            "docker.io/library/python@" + CUSTOM);
        var catalog = new BuildEnvironmentPlan.Catalog(Map.of(),
            Map.of(),
            true,
            true,
            true,
            true,
            List.of(release),
            "scope");
        var plan = new BuildEnvironmentPlan(1,
            true,
            IMAGE,
            List.of(),
            true,
            catalog);
        String proof =
            "Environment catalog: " +
            CUSTOM +
            " " +
            SPARE +
            "\n" +
            FIRST +
            "\nEnvironment trial: PASSED\nEnvironment trial: CHECKED";
        assertTrue(accepts(plan, evidence(proof, SPARE, IMAGE), IMAGE));
        assertTrue(accepts(plan,
                evidence("Environment trial: CHECKED", IMAGE, IMAGE),
                IMAGE));
        for (String invalid : List.of(proof.replace(CUSTOM, IMAGE),
            proof.replace("PASSED", "FAILED"),
            proof.replace("CHECKED", ""),
            proof.replace("PASSED", "STARTED"),
            FIRST)) {
            assertFalse(accepts(plan, evidence(invalid, SPARE, IMAGE), IMAGE));
        }
        project("no-injection");
        assertThrows(BuildException.class, () ->
            service.save("no-injection",
                new BuildEnvironmentPlan(0,
                    true,
                    IMAGE,
                    List.of(),
                    true,
                    catalog),
                "admin"));
        var noTrial = new BuildEnvironmentPlan.Catalog(Map.of(),
            Map.of(),
            true,
            true,
            false,
            false,
            List.of(),
            null);
        assertThrows(BuildException.class, () ->
            service.save("no-injection",
                new BuildEnvironmentPlan(0,
                    true,
                    IMAGE,
                    List.of(),
                    true,
                    noTrial),
                "admin"));
    }
}

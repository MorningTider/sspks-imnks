package com.morningtider.spk.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.scheduling.BuildExecutor;
import com.morningtider.spk.build.scheduling.LocalBuildScheduler;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.platform.component.DependencyVerifications;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.DependencySources.Group;
import com.morningtider.spk.platform.dto.DependencySources.Route;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * 通过真实任务租约和模拟执行端回传验证免脚本构建的隔离边界。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-trial-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
    })
@AutoConfigureMockMvc
@Transactional
class AutoVerifyFlowTest {

    private static final List<String> TRACE = List.of("claimed:0",
        "fetch-source:1",
        "prepare-toolchain:2",
        "prepare-dependencies:3",
        "custom-stage-1:4",
        "assemble-spk:5",
        "validate-spk:6",
        "upload-spk:7");

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private PackageStore packages;

    @Resource
    private DependencySourcesService sources;

    @Resource
    private DependencyVerifications probes;

    @Resource
    private MockMvc mvc;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("test.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
        properties.add("SPK_NETWORK_CATALOG_DIR", () ->
            storage.resolve("catalog").toString());
    }

    private void project(String id, String repo, String source) {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch,deployment_policy)
            VALUES(?,?,?,?, 'main','main','CONTAINER_ALLOWED')
            """,
            id,
            id,
            repo,
            source);
    }

    @Test
    void rejectsUnmanagedTransport() {
        project("external", "https://example.org/team/source", "BRANCH");
        assertThrows(BuildException.class, () ->
            pipelines.approveVerification("external", "tester"));
    }

    private MockHttpServletRequestBuilder worker(String endpoint) {
        return post("/api/worker/builds/" + endpoint)
            .with(user("catalog-agent").roles("WORKER"))
            .with(csrf());
    }

    @ParameterizedTest
    @CsvSource({ "legacy,BRANCH,false", "managed,TAG,true" })
    void onlyWorkersSupportingTheActiveCatalogCanClaim(String id,
        String source,
        boolean managed) throws Exception {
        String repository = "https://github.com/team/" + id;
        project(id, repository, source);
        BuildPipelineDto revision = pipelines.approveVerification(id, "tester");
        UpstreamCheckDto checked = new UpstreamCheckDto(new UpstreamCandidateDto(source, "main", "a".repeat(40)),
            "NEW",
            "",
            repository,
            null);
        BuildTaskDto queued = enqueue(revision, checked, id + "-run");
        String fingerprint = sources.read().catalog();
        Group group = new Group("npm", List.of(new Route("npm-cn", "@direct")));
        sources.save(new DependencySources(0, fingerprint, List.of(group)),
            "tester");
        if (managed) sources.saveCatalog(sources.catalog(), "tester");
        MockHttpServletRequestBuilder request = worker("claim")
            .param("platformPipeline", "true")
            .param("spkVersionOverride", "true")
            .param("pipelineSchemaVersion", "21")
            .param("upgradeHooks", "true")
            .param("httpsGit", "true")
            .param("heartbeat", "true")
            .param("dependencySourcesSha256", fingerprint)
            .param("dependencyCatalog", "true");
        if (managed) {
            mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());
            assertEquals("QUEUED", tasks.progress(queued.id()).task().state());
            request.param("dependencyCatalogV2", "true");
        }
        mvc.perform(request)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.task.id").value(queued.id()))
            .andExpect(jsonPath("$.data.dependencySources.catalog").value(fingerprint));
    }

    @Test
    void oldPollCannotConsumeNewProfileProbe() throws Exception {
        String catalog = sources
            .saveCatalog(sources.catalog(), "tester")
            .catalog();
        String path = "dependency-probes/claim";
        mvc.perform(worker(path).param("dependencyCatalogV2", "true")).andExpect(status().isOk());
        String id = probes
            .start("tester",
                catalog,
                "npm",
                new Route("npm-cn", "@direct"),
                "catalog-agent")
            .id();
        mvc.perform(worker(path))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(worker(path).param("dependencyCatalogV2", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.id").value(id))
            .andExpect(jsonPath("$.data.dependencySources.managedCatalog").value(catalog));
    }

    @ParameterizedTest
    @CsvSource({
        "sample,BRANCH,https://github.com/team/a,21",
        "second,TAG,https://github.com/org/b.git,22",
    })
    void freshPerRunAndNeverPublishable(String id,
        String source,
        String repository,
        int schema) throws Exception {
        project(id, repository, source);
        BuildPipelineDto revision = pipelines.approveVerification(id, "tester");
        assertEquals("tester", revision.approvedBy());
        assertThrows(BuildException.class, () ->
            pipelines.create(id, revision));
        assertThrows(BuildException.class, () ->
            pipelines.publishRecipe("clone", id, revision.id(), "tester"));
        UpstreamCandidateDto candidate = new UpstreamCandidateDto(source,
            "main",
            "b".repeat(40));
        UpstreamCheckDto checked = new UpstreamCheckDto(candidate,
            "NEW",
            "",
            repository,
            null);
        assertThrows(BuildException.class, () ->
            enqueue(revision, checked, null));
        assertThrows(BuildException.class, () ->
            enqueue(revision,
                new UpstreamCheckDto(candidate,
                    "NEW",
                    "",
                    repository,
                    "private"),
                "run1"));
        BuildTaskDto first = enqueue(revision, checked, "run1");
        assertEquals(first.id(), enqueue(revision, checked, "run1").id());
        db.update("""
            INSERT INTO upstream_workflow_runs(id,project_id,revision,steps_json,candidate_json,state,next_step,created_at,available_at,build_id)
            VALUES('run1',?,?,'[]','{}','RUNNING',1,1,1,?)
            """,
            id,
            revision.id(),
            first.id());
        assertNull(claim(20));
        BuildClaimDto claim = claim(schema);
        assertEquals(first.id(), claim.task().id());
        assertTrue(claim
                .pipeline()
                .packageInfo()
                .contains("sspks_verification_only=\"yes\""));
        byte[] spk = spk(claim.pipeline(), claim.pipeline().serviceScript());
        String proof =
            "SPK_AUTO_VERIFY " +
            candidate.commitSha() +
            " " +
            DigestUtils.sha256Hex(spk) +
            " SPK-PROBE-" +
            "c".repeat(32);
        assertThrows(BuildException.class, () -> finish(claim, spk, ""));
        assertThrows(BuildException.class, () ->
            finish(claim,
                spk,
                proof.replace(candidate.commitSha(), "e".repeat(40))));
        assertThrows(BuildException.class, () ->
            finish(claim,
                spk,
                proof.replace(DigestUtils.sha256Hex(spk), "a".repeat(64))));
        byte[] modified = spk(claim.pipeline(), "#!/bin/sh\nexit 0\n");
        String changed = proof.replace(DigestUtils.sha256Hex(spk),
            DigestUtils.sha256Hex(modified));
        assertThrows(BuildException.class, () ->
            finish(claim, modified, changed));
        BuildTaskDto done = finish(claim, spk, proof);
        assertEquals("SUCCEEDED", done.state());
        assertEquals(done.artifactId(), finish(claim, spk, proof).artifactId());
        assertEquals("VERIFICATION_ONLY",
            packages.find(done.artifactId(), false).getState());
        assertThrows(ArtifactException.class, () ->
            packages.approveFromWorkflow(done.artifactId(), "tester", null));
        assertThrows(ArtifactException.class, () ->
            packages.find(done.artifactId(), true));
        BuildTaskDto next = enqueue(revision, checked, "run2");
        assertNotEquals(done.id(), next.id());
        BuildClaimDto nextClaim = claim(schema);
        assertNotEquals(claim.pipeline().packageInfo(),
            nextClaim.pipeline().packageInfo());
    }

    @Test
    void localRejectedReceiptFinishesWithoutLeavingLeaseRunning() throws Exception {
        String repository = "https://github.com/team/source";
        project("local", repository, "BRANCH");
        BuildPipelineDto revision = pipelines.approveVerification("local",
            "tester");
        UpstreamCandidateDto candidate = new UpstreamCandidateDto("BRANCH",
            "main",
            "d".repeat(40));
        UpstreamCheckDto checked = new UpstreamCheckDto(candidate,
            "NEW",
            "",
            repository,
            null);
        BuildTaskDto task = enqueue(revision, checked, "local-run");
        BuildClaimDto claim = claim(21);
        BuildExecutor.Session session = mock(BuildExecutor.Session.class);
        byte[] spk = spk(claim.pipeline(), claim.pipeline().serviceScript());
        when(session.execute(claim, null)).thenReturn(new BuildExecutor.Result(null,
                null,
                TRACE,
                "sha256:" + "c".repeat(64),
                "linux/amd64",
                null,
                null,
                new MockMultipartFile("file", spk),
                false));
        LocalBuildScheduler scheduler = new LocalBuildScheduler();
        ReflectionTestUtils.setField(scheduler, "tasks", tasks);
        try {
            ReflectionTestUtils.invokeMethod(scheduler,
                "runClaimedBuild",
                session,
                claim);
        } finally {
            scheduler.stop();
        }
        BuildTaskDto failed = tasks.progress(task.id()).task();
        assertEquals("FAILED", failed.state());
        assertEquals("upload-spk", failed.failureStage());
        assertNull(failed.artifactId());
    }

    private BuildTaskDto enqueue(BuildPipelineDto revision,
        UpstreamCheckDto checked,
        String key) {
        return tasks.enqueueWorkflow(revision.projectId(),
            checked,
            revision.id(),
            null,
            null,
            null,
            key,
            false,
            List.of(),
            null,
            Map.of(),
            "linux/amd64");
    }

    private BuildClaimDto claim(int schema) {
        return tasks.claim(true,
            true,
            schema,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
    }

    private BuildTaskDto finish(BuildClaimDto claim,
        byte[] spk,
        String proof) throws Exception {
        MockMultipartFile logs = new MockMultipartFile("buildLog",
            "build-stage-logs.json",
            "application/json",
            ("{\"validate-spk\":\"" + proof + "\"}").getBytes(StandardCharsets.UTF_8));
        return tasks.finish(claim.task().id(),
            claim.leaseId(),
            null,
            null,
            TRACE,
            "sha256:" + "c".repeat(64),
            "linux/amd64",
            logs,
            null,
            new MockMultipartFile("file", spk));
    }

    private byte[] spk(BuildPipelineDto revision,
        String hook) throws Exception {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(payload))) {
            entry(tar, "app", "payload".getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(result)) {
            entry(tar,
                "INFO",
                revision.packageInfo().getBytes(StandardCharsets.UTF_8));
            entry(tar, "package.tgz", payload.toByteArray());
            for (String script : List.of("postinst",
                "preuninst",
                "postuninst",
                "postupgrade")) {
                entry(tar,
                    "scripts/" + script,
                    "#!/bin/sh\nexit 0\n".getBytes(StandardCharsets.UTF_8));
            }
            for (String script : List.of("start-stop-status",
                "preinst",
                "preupgrade")) {
                entry(tar,
                    "scripts/" + script,
                    hook.getBytes(StandardCharsets.UTF_8));
            }
        }
        return result.toByteArray();
    }

    private void entry(TarArchiveOutputStream tar,
        String name,
        byte[] data) throws Exception {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        if (name.startsWith("scripts/")) entry.setMode(0755);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }
}

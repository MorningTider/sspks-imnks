package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.scheduling.BuildExecutor;
import com.morningtider.spk.build.scheduling.PythonBuildExecutor;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import jakarta.annotation.Resource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在禁用公共工具目录的环境下验证脚本工具锁、归档输入和 Worker 领取范围。
 */
@SpringBootTest(properties = {
        "platform.admin-password=local-trial-test",
        "platform.repository-base-url=https://repo.example/",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_TOOLCHAIN_PUBLIC_ENABLED=false",
    })
@Transactional
class ScriptToolchainFlowTest {

    @Resource
    private UpgradeDeclarations bindingCatalog;

    private static final String IMAGE = "sha256:" + "c".repeat(64);
    private static final String SHA = "a".repeat(64);
    private static final String LOCK =
        "linux/amd64;python=3.12.11;git=2.49.0;bash=5;docker=28.0.1;buildx=0.21.1";

    @TempDir
    static Path storage;

    @Resource
    private JdbcTemplate db;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private BuildEnvironmentService environments;

    @Resource
    private ToolchainCatalog tools;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + storage.resolve("test.db"));
        properties.add("platform.storage", () ->
            storage.resolve("spks").toString());
    }

    @BeforeEach
    void project() {
        db.update("""
            INSERT INTO upstream_projects(id,name,repository,source,ref_name,fallback_branch,deployment_policy)
            VALUES('p','Repository','https://github.com/team/repo','BRANCH','main','main','CONTAINER_ALLOWED')
            """);
    }

    private BuildPipelineStageDto stage(String executor,
        String template,
        String lock,
        String image,
        Integer timeout,
        String archive,
        String input) {
        return new BuildPipelineStageDto("compile",
            image,
            ".",
            "echo ready",
            "dist",
            executor,
            "app",
            List.of(),
            archive,
            input,
            timeout,
            null,
            null,
            null,
            null,
            null,
            template,
            lock);
    }

    private BuildPipelineDto save(BuildPipelineStageDto... steps) {
        BuildPipelineDto draft = new BuildPipelineDto(null,
            "p",
            "application",
            IMAGE,
            ".",
            "dist",
            "",
            "",
            null,
            null,
            null,
            null,
            null,
            "app",
            null,
            List.of(steps),
            null,
            null,
            null);
        BuildPipelineDto saved = pipelines.create("p", draft);
        return pipelines.approve("p", saved.id(), "tester");
    }

    private void enqueue(BuildPipelineDto revision,
        Map<String, String> archives) {
        UpstreamCandidateDto candidate = new UpstreamCandidateDto("BRANCH",
            "main",
            "b".repeat(40));
        UpstreamCheckDto checked = new UpstreamCheckDto(candidate,
            "NEW",
            "",
            "https://github.com/team/repo",
            null);
        tasks.enqueueWorkflow("p",
            checked,
            revision.id(),
            null,
            null,
            null,
            null,
            false,
            List.of(),
            null,
            archives,
            "linux/amd64");
    }

    private BuildClaimDto claim(int capability) {
        return tasks.claim(true,
            true,
            capability,
            true,
            true,
            true,
            true,
            WorkerLease.LOCAL_ACCOUNT);
    }

    @Test
    void workerReceivesTheAuthorizedSnapshotEvenWhenPolicyChangesWhileQueued() {
        BuildPipelineDto revision = save(stage("buildkit-shell", "buildkit", LOCK, IMAGE, 120, null, null));
        BuildEnvironmentPlan approved = environments.save("p",
            new BuildEnvironmentPlan(0,
                true,
                IMAGE,
                List.of("sha256:" + SHA),
                true),
            "admin");
        enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA));
        environments.save("p",
            new BuildEnvironmentPlan(approved.revision(),
                false,
                "",
                List.of(),
                false),
            "admin");
        assertFalse(environments.read("p").enabled());
        BuildClaimDto claimed = claim(20);
        assertEquals(approved, environments.forTask(claimed.task().id()));
        assertEquals(approved, claimed.environmentPlan());
        assertEquals(IMAGE, claimed.task().image());
        assertEquals(IMAGE, claimed.pipeline().stages().getFirst().image());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void matchingAuthorizationIsRequiredAtEnqueueTime(boolean differentBase) {
        BuildPipelineDto revision = save(stage("shell",
                "script",
                "linux/amd64;bash=5.2",
                IMAGE,
                90,
                null,
                null));
        if (differentBase) {
            environments.save("p",
                new BuildEnvironmentPlan(0,
                    true,
                    "sha256:" + "d".repeat(64),
                    List.of("sha256:" + SHA),
                    false),
                "admin");
        }
        enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA));
        environments.save("p",
            new BuildEnvironmentPlan(environments.read("p").revision(),
                true,
                IMAGE,
                List.of("sha256:" + SHA),
                true),
            "admin");
        BuildClaimDto claimed = claim(19);
        assertNull(environments.forTask(claimed.task().id()));
        assertNull(claimed.environmentPlan());
        assertEquals(IMAGE, claimed.pipeline().stages().getFirst().image());
    }

    @Test
    void scriptKeepsFixedArchiveAndAppearsInRecentLocks() {
        BuildPipelineStageDto step = stage("shell",
            "script",
            "linux/amd64;bash=5.2;python=3.12.1.1",
            IMAGE,
            90,
            SHA,
            null);
        BuildPipelineDto revision = save(step);
        assertEquals(19, revision.schemaVersion());
        assertEquals(step, revision.stages().getFirst());
        ToolchainCatalog.Pin pin = tools.overview().locks().getFirst();
        assertEquals("script", pin.template());
        assertEquals(step.toolchainLock(), pin.lock());
        assertEquals(IMAGE, pin.image());
        enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA));
        assertNull(claim(18));
        assertEquals(step, claim(19).pipeline().stages().getFirst());
    }

    @Test
    void buildkitBindsNamedInputOnlyOnCapableWorkers() {
        BuildPipelineDto revision = save(stage("buildkit-shell", "buildkit", LOCK, IMAGE, 120, null, "deps"));
        assertEquals(20, revision.schemaVersion());
        assertEquals("deps", revision.stages().getFirst().dependencyInput());
        enqueue(revision,
            Map.of(BuildClaimDto.APPLICATION_BUILD, SHA, "deps", SHA));
        assertNull(claim(18));
        assertNull(claim(19));
        assertEquals(stage("buildkit-shell", "buildkit", LOCK, IMAGE, 120, SHA, null),
            claim(20).pipeline().stages().getFirst());
    }

    @ParameterizedTest
    @ValueSource(ints = { 14, 16 })
    void ordinaryWorkerSkipsOlderBuildkitTasks(int version) {
        BuildPipelineDto revision = save(stage("buildkit-shell",
                null,
                null,
                IMAGE,
                version == 16 ? 120 : null,
                null,
                null));
        assertEquals(version, revision.schemaVersion());
        enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA));
        assertNull(claim(19));
        assertEquals(version, claim(20).pipeline().schemaVersion());
    }

    @Test
    void disabledPublicToolchainBlocksTheWheelDeclarationBeforeQueueing() {
        BuildPipelineDto revision = save(new BuildPipelineStageDto("prepare",
                IMAGE,
                ".",
                "# spk:python-wheels 3.11 different-service==2.0\necho ready",
                "dist",
                "buildkit-shell",
                "app",
                List.of(),
                null));
        BuildException blocked = assertThrows(BuildException.class, () ->
            enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA)));
        assertEquals(BuildErrorCode.TOOLCHAIN_UNAVAILABLE.getCode(),
            blocked.getErrorCode());
        assertNull(claim(20));
    }

    @Test
    void rejectsWrongArchitectureBeforeQueueing() {
        BuildPipelineDto revision = save(stage("shell",
                "script",
                "linux/arm64;bash=5;python=3",
                IMAGE,
                null,
                null,
                null));
        BuildException failure = assertThrows(BuildException.class, () ->
            enqueue(revision, Map.of(BuildClaimDto.APPLICATION_BUILD, SHA)));
        assertEquals(BuildErrorCode.BUILD_TARGET_INVALID.getCode(),
            failure.getErrorCode());
    }

    @Test
    void rejectsConflictingArchiveSources() {
        assertThrows(BuildException.class, () ->
            save(stage("shell", "script", LOCK, IMAGE, null, SHA, "deps")));
    }

    @Test
    void publicTemplateAndClientLocksCannotShareARevision() {
        BuildPipelineStageDto publicStep = new BuildPipelineStageDto("prepare",
            "docker.io/library/node@" + IMAGE,
            ".",
            "build",
            "dist",
            "npm",
            "prepare",
            List.of(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "npm",
            "linux/amd64;node=24.0.0");
        assertTrue(ToolchainCatalog.validPin(publicStep));
        assertThrows(BuildException.class, () ->
            save(publicStep,
                stage("shell", "script", LOCK, IMAGE, null, null, null)));
        assertThrows(BuildException.class, () ->
            save(publicStep,
                stage("buildkit-shell",
                    "buildkit",
                    LOCK,
                    IMAGE,
                    null,
                    null,
                    null)));
    }

    @ParameterizedTest
    @ValueSource(ints = { 19, 20 })
    void localWorkerAnnouncesClientToolSupport(int schema,
        @TempDir Path root) throws Exception {
        Path database = root.resolve("db/platform data.db");
        String config =
            schema == 19 ? "" : root.resolve("trusted config").toString();
        Path artifacts = root.resolve("repository/spk");
        Files.writeString(root.resolve("build-worker.py"),
            """
            printf '%s' "$SPK_UPGRADE_ARTIFACTS" > "$TMPDIR/repository"
            printf '%s' "$SPK_UPGRADE_DATABASE" > "$TMPDIR/database"
            printf '%s' "$SPK_ACCEPTANCE_CONFIG" > "$TMPDIR/config"
            """ +
                (schema == 20
                    ? "printf revA,revB > \"$2/buildkit-pnpm-revisions\"\n"
                    : "") +
                "printf '" +
                schema +
                "' > \"$2/ready\"\ncat >/dev/null\n");
        PythonBuildExecutor executor = new PythonBuildExecutor();
        ReflectionTestUtils.setField(executor,
            "bindingCatalog",
            bindingCatalog);
        ReflectionTestUtils.setField(executor, "toolsDirectory", root);
        ReflectionTestUtils.setField(executor, "storage", artifacts);
        ReflectionTestUtils.setField(executor, "configDirectory", config);
        String location =
            schema == 19
                ? database.toString()
                : database.toUri().toASCIIString();
        ReflectionTestUtils.setField(executor,
            "datasource",
            "jdbc:sqlite:" + location + "?busy_timeout=1000");
        ReflectionTestUtils.setField(executor, "stateDirectory", root);
        ReflectionTestUtils.setField(executor, "python", "/bin/sh");
        ReflectionTestUtils.setField(executor,
            "environmentMonitor",
            new BuildEnvironmentMonitor());
        try (BuildExecutor.Session session = executor.prepare()) {
            assertEquals(schema, session.schemaVersion());
            assertEquals(schema == 20 ? "revA,revB" : "",
                session.buildkitPnpmRevisions());
            assertEquals(config, Files.readString(root.resolve("config")));
            assertEquals(database.toString(),
                Files.readString(root.resolve("database")));
            assertEquals(artifacts.toString(),
                Files.readString(root.resolve("repository")));
        }
    }

    @Test
    void onlyApprovedClientToolsAndLocalImagesCanBePinned() {
        assertTrue(ToolchainCatalog.validPin(stage("shell",
                    "script",
                    "linux/arm64;bash=5;git=2",
                    IMAGE,
                    null,
                    null,
                    null)));
        assertFalse(ToolchainCatalog.validPin(stage("shell", "buildkit", LOCK, IMAGE, null, null, null)));
        assertFalse(ToolchainCatalog.validPin(stage("buildkit-shell", "script", LOCK, IMAGE, null, null, null)));
        assertFalse(ToolchainCatalog.validPin(stage("shell",
                    "script",
                    LOCK,
                    "docker.io/library/python@" + IMAGE,
                    null,
                    null,
                    null)));
        for (String lock : List.of("linux/amd64",
            "linux/amd64;docker=28;buildx=0.21",
            "linux/amd64;bash=5;docker=28;buildx=0.21;python=3.2.1.1.2",
            "linux/amd64;bash=5;docker=28",
            "linux/amd64;bash=5;buildx=0.21",
            LOCK + ";git=1",
            LOCK + ";npm=10",
            LOCK + ";sha512=" + SHA + SHA,
            LOCK + ";python=latest")) {
            assertFalse(ToolchainCatalog.validPin(stage("buildkit-shell",
                        "buildkit",
                        lock,
                        IMAGE,
                        null,
                        null,
                        null)),
                lock);
        }
    }

    private boolean scriptPin(String command, String lock) {
        return ToolchainCatalog.validPin(new BuildPipelineStageDto("prepare",
                IMAGE,
                ".",
                command,
                "dist",
                "shell",
                "prepare",
                List.of(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "script",
                lock));
    }

    @Test
    void scriptPinRequiresBashAndDetectedExecutables() {
        String shell = "linux/amd64;bash=5.2";
        assertTrue(scriptPin("echo .git python3.12 git-lfs", shell));
        assertTrue(scriptPin("git status\n/usr/bin/python3 -V", LOCK));
        assertFalse(scriptPin("git status", shell));
        assertFalse(scriptPin("/usr/bin/python3 -V", shell + ";git=2.40"));
        assertFalse(scriptPin("echo ok", "linux/amd64;git=2"));
        assertFalse(scriptPin("", shell));
        assertFalse(scriptPin("echo ok", null));
    }
}

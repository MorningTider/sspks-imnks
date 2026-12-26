package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.service.impl.WorkflowResources.VerifiedPackage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 使用临时工具校验成品包验收协议，不连接真实数据库或 Docker。
 */
class WorkflowPostgresUpgradeTest {

    @TempDir
    Path root;

    private final WorkflowPostgresUpgrade upgrade =
        new WorkflowPostgresUpgrade();
    private final Slot slot = new Slot("PENDING",
        null,
        null,
        null,
        1,
        0,
        null,
        List.of(),
        null,
        null,
        null);
    private VerifiedPackage verified;
    private Path script;

    @BeforeEach
    void setup() throws IOException {
        root = root.toRealPath();
        script = root.resolve("sspks_upgrade_contract.py");
        verified = new VerifiedPackage(Files.createFile(root.resolve("test package.spk")),
            "AB".repeat(32));
        ReflectionTestUtils.setField(upgrade, "python", "python3");
        ReflectionTestUtils.setField(upgrade, "toolsDirectory", root);
        ReflectionTestUtils.setField(upgrade,
            "stateDirectory",
            root.resolve("state"));
        ReflectionTestUtils.setField(upgrade,
            "storage",
            root.resolve("artifacts"));
        ReflectionTestUtils.setField(upgrade,
            "datasource",
            "jdbc:sqlite:" +
                root.resolve("test db.sqlite").toUri() +
                "?busy_timeout=5000");
    }

    @Test
    void passesOnlyVerifiedArgumentsAndPrivateWorkspace() throws IOException {
        Files.writeString(script,
            """
            import os, sys
            from pathlib import Path
            script = Path(__file__)
            root = script.parent
            assert script.is_absolute() and sys.dont_write_bytecode
            assert sys.argv[1:] == ['--verify-postgresql18', str(root / 'test package.spk'), 'ab' * 32]
            assert Path(os.environ['TMPDIR']).parent == root / 'state'
            assert Path(os.environ['TMPDIR']) == Path.cwd()
            assert Path(os.environ['SPK_UPGRADE_DATABASE']) == root / 'test db.sqlite'
            assert Path(os.environ['SPK_UPGRADE_ARTIFACTS']) == root / 'artifacts'
            assert 'SPK_UPGRADE_DATA_ROOT' in os.environ
            assert not {'USER','JAVA_HOME','PYTHONPATH','DOCKER_CONFIG','SPK_GIT_HTTPS_PROXY'} & os.environ.keys()
            print('private' * 10000)
            print('SSPKS_UPGRADE_CROSS')
            print('private', file=sys.stderr)
            """);
        Slot result = verify();
        assertEquals("SUCCEEDED", result.state());
        assertEquals("artifact", result.artifactId());
        assertTrue(result.message().contains("跨版本升级"));
        assertFalse(result.log().toString().contains("private"));
        assertCleaned();
    }

    @Test
    void replayIsNotReportedAsCrossVersion() throws IOException {
        Files.writeString(script, "print('SSPKS_UPGRADE_REPLAY')");
        Slot result = verify();
        assertEquals("SUCCEEDED", result.state());
        assertTrue(result.message().contains("同版重放"));
        assertTrue(result.message().contains("未验证跨版本"));
    }

    @Test
    void rejectsMissingToolWrongOutputNonZeroExitAndMalformedDigest() throws IOException {
        Slot missing = verify();
        assertEquals("FAILED", missing.state());
        for (String body : List.of("print('private')",
            "print('SSPKS_UPGRADE_CROSS'); print('private')",
            "print('SSPKS_UPGRADE_REPLAY'); raise SystemExit(1)",
            "print(' SSPKS_UPGRADE_REPLAY')",
            "import sys; print('SSPKS_UPGRADE_CROSS', file=sys.stderr)")) {
            Files.writeString(script, body);
            Slot failed = verify();
            assertEquals("FAILED", failed.state());
            assertNull(failed.artifactId());
            assertEquals(missing.message(), failed.message());
            assertFalse(failed.log().toString().contains("private"));
        }
        Files.writeString(script, "print('SSPKS_UPGRADE_CROSS')");
        verified = new VerifiedPackage(verified.file(), "invalid");
        assertEquals("FAILED", verify().state());
        assertCleaned();
    }

    @Test
    void interruptionStopsTheCheckAndPreservesInterruptStatus() throws Exception {
        Files.writeString(script,
            """
            import time
            from pathlib import Path
            Path(__file__).with_suffix('.ready').touch()
            time.sleep(15)
            print('SSPKS_UPGRADE_CROSS')
            """);
        FutureTask<Slot> task = new FutureTask<>(() -> {
            Slot result = verify();
            assertTrue(Thread.currentThread().isInterrupted());
            return result;
        });
        Thread worker = Thread.ofPlatform().start(task);
        Path started = root.resolve("sspks_upgrade_contract.ready");
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(started) &&
                !task.isDone() &&
                System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(Files.exists(started));
        } finally {
            worker.interrupt();
        }
        assertEquals("FAILED", task.get(5, TimeUnit.SECONDS).state());
        assertCleaned();
    }

    @Test
    void onlyExactPostgresPackageRunsAfterCompatibilityCheck() throws IOException {
        Files.writeString(script, "print('SSPKS_UPGRADE_CROSS')");
        WorkflowExecution execution = new WorkflowExecution();
        WorkflowResources resources = mock(WorkflowResources.class);
        WorkflowSnapshots snapshots = mock(WorkflowSnapshots.class);
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        ReflectionTestUtils.setField(execution, "flowResources", resources);
        ReflectionTestUtils.setField(execution, "flowSnapshots", snapshots);
        ReflectionTestUtils.setField(execution, "postgresUpgrade", upgrade);
        when(resources.packageFile(run, null, "artifact")).thenReturn(verified);
        when(snapshots.project(run.getProjectId())).thenReturn(mock(UpstreamProjectDto.class));
        Step step = mock(Step.class);
        when(step.id()).thenReturn("verify");
        when(step.kind()).thenReturn(Kind.VERIFY_SPK);
        when(step.targetArchitecture()).thenReturn("x86_64");
        when(step.value()).thenReturn("7.4-90080");
        Binding node = new Binding(step, "draft", "draft", Set.of("draft"));
        try (MockedStatic<SpkInspector> inspector = mockStatic(SpkInspector.class)) {
            inspector
                .when(() -> SpkInspector.inspectForStorage(verified.file()))
                .thenReturn(info("postgresql18", "armv8"),
                    info("postgresql18_ext_vector", "x86_64"),
                    info("postgresql18", "x86_64"));
            assertEquals("FAILED", execute(execution, run, node).state());
            Slot other = execute(execution, run, node);
            assertEquals("SUCCEEDED", other.state());
            assertFalse(other.message().contains("跨版本"));
            assertFalse(Files.exists(root.resolve("state")));
            assertTrue(execute(execution, run, node).message().contains("跨版本升级"));
        }
        assertCleaned();
    }

    private Slot execute(WorkflowExecution execution,
        UpstreamWorkflowRunDo run,
        Binding node) {
        Slot draft = slot.result("SUCCEEDED", "artifact", null, null);
        return ReflectionTestUtils.invokeMethod(execution,
            "executeStep",
            run,
            List.of(node),
            node,
            Map.of("draft", draft),
            slot);
    }

    private SpkInspector.PackageInfo info(String name, String arch) {
        return new SpkInspector.PackageInfo(new byte[0],
            Map.of("package", name, "arch", arch, "os_min_ver", "7.2-64570"));
    }

    private Slot verify() {
        return upgrade.verify(verified, slot, "artifact", "静态校验通过");
    }

    private void assertCleaned() throws IOException {
        try (Stream<Path> entries = Files.list(root.resolve("state"))) {
            assertEquals(0, entries.count());
        }
    }
}

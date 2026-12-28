package com.morningtider.spk.verification.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.exception.VerificationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/** 用临时工具检查参数、报告、进程中断与隔离。 */
class VerificationToolTest {

    static final String WRITER = """
    import json, os, sys
    from pathlib import Path
    args=sys.argv[1:]
    if '--validate-policy' in args:
        assert 'invalid' not in json.loads(Path(args[1]).read_text())
        sys.exit()
    status = 'PREVIEW' if '--preview' in args else 'PASSED'
    report=dict(schemaVersion=1,packageId='example',version='1.0-1',sha256='ab'*32,
       previousVersion=None,scope='REPLAY',status=status,fingerprint='fa'*32,
       capabilities=['http'],evidence=[dict(kind='operation',source='GET /private-route',value='200')],
       checks=[dict(id='archive',status='PASSED',detail='ok')],diagnostics=[],
       plan=json.loads(Path(args[args.index('--policy')+1]).read_text()))
    output=Path(args[args.index('--output')+1])
    output.write_text(json.dumps(report))
    """;

    @TempDir
    Path root;

    private final VerificationTool upgrade = new VerificationTool();
    private final ObjectMapper mapper = new ObjectMapper();
    private Target verified;
    private Path script;

    @BeforeEach
    void setup() throws IOException {
        root = root.toRealPath();
        script = root.resolve("sspks_acceptance.py");
        verified = new Target(Files.createFile(root.resolve("test package.spk")),
            "artifact",
            "AB".repeat(32),
            "example",
            "1.0-1");
        ReflectionTestUtils.setField(upgrade, "mapper", mapper);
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
            WRITER +
                """
                import os, sys
                from pathlib import Path
                script = Path(__file__)
                root = script.parent
                assert script.is_absolute() and sys.dont_write_bytecode
                assert args[:4] == ['--artifact', str(root / 'test package.spk'), '--sha256','ab'*32]
                assert Path(os.environ['TMPDIR']).parent == root / 'state'
                assert Path(os.environ['TMPDIR']) == Path.cwd()
                assert Path(os.environ['SPK_UPGRADE_DATABASE']) == root / 'test db.sqlite'
                assert Path(os.environ['SPK_UPGRADE_ARTIFACTS']) == root / 'artifacts'
                assert 'SPK_UPGRADE_DATA_ROOT' in os.environ
                assert not {'USER','JAVA_HOME','PYTHONPATH','DOCKER_CONFIG','SPK_GIT_HTTPS_PROXY'} & os.environ.keys()
                print('private' * 10000)
                print('private', file=sys.stderr)
                """);
        assertEquals("PASSED",
            upgrade.invoke(mapper.createObjectNode(), verified, false).status());
        assertEquals("PREVIEW",
            upgrade.invoke(mapper.createObjectNode(), verified, true).status());
        assertCleaned();
    }

    @Test
    void projectPolicyCannotSelectAcceptanceConfig() throws IOException {
        Files.writeString(script,
            WRITER +
                """
                expected = Path(__file__).parent / "trusted config"
                assert Path(os.environ["SPK_ACCEPTANCE_CONFIG"]) == expected
                """);
        ReflectionTestUtils.setField(upgrade,
            "configDirectory",
            root.resolve("trusted config").toString());
        assertEquals("PASSED",
            upgrade
                .invoke(mapper
                        .createObjectNode()
                        .put("SPK_ACCEPTANCE_CONFIG", "/project/path"),
                    verified,
                    false)
                .status());
        ReflectionTestUtils.setField(upgrade, "configDirectory", "");
        Files.writeString(script,
            WRITER +
                """
                assert "SPK_ACCEPTANCE_CONFIG" not in os.environ
                """);
        assertEquals("PASSED",
            upgrade
                .invoke(mapper
                        .createObjectNode()
                        .put("SPK_ACCEPTANCE_CONFIG", "/project/path"),
                    verified,
                    false)
                .status());
        assertCleaned();
    }

    @Test
    void blocksMissingToolTamperedReportsAndUnsuccessfulExit() throws IOException {
        assertThrows(VerificationException.class, this::verifyFailure);
        for (String scriptBody : List.of("print('private')",
            WRITER + "raise SystemExit(1)",
            WRITER + "output.write_text('x'*262145)",
            WRITER.replace("'ab'*32", "'cd'*32"),
            WRITER.replace("status='PASSED'", "status='FAILED'"),
            WRITER.replace("version='1.0-1'", "version='1.0-2'"))) {
            Files.writeString(script, scriptBody);
            assertThrows(VerificationException.class, this::verifyFailure);
            assertCleaned();
        }
        Files.writeString(script, WRITER);
        verified = new Target(verified.file(),
            "artifact",
            "invalid",
            "example",
            "1.0-1");
        assertThrows(VerificationException.class, this::verifyFailure);
        assertCleaned();
    }

    @Test
    void cannotBypassRequiredChecksWithOnlyAStatus() throws IOException {
        Files.writeString(script, WRITER);
        for (String data : List.of("{\"mode\":\"REQUIRED\"}",
            "{\"required\":[\"api\"]}",
            "{\"requireBaseline\":true}")) {
            assertThrows(VerificationException.class, () ->
                upgrade.invoke(mapper.readTree(data), verified, false));
        }
    }

    private void verifyFailure() {
        upgrade.invoke(mapper.createObjectNode(), verified, false);
    }

    @Test
    void interruptionStopsTheCheckAndPreservesInterruptStatus() throws Exception {
        Files.writeString(script,
            """
            import time
            from pathlib import Path
            Path(__file__).with_suffix('.ready').touch()
            time.sleep(15)
            """);
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            assertThrows(VerificationException.class, this::verifyFailure);
            assertTrue(Thread.currentThread().isInterrupted());
            return true;
        });
        Thread worker = Thread.ofPlatform().start(task);
        Path started = root.resolve("sspks_acceptance.ready");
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
        assertTrue(task.get(5, TimeUnit.SECONDS));
        assertCleaned();
    }

    private void assertCleaned() throws IOException {
        try (Stream<Path> entries = Files.list(root.resolve("state"))) {
            assertEquals(0, entries.count());
        }
    }
}

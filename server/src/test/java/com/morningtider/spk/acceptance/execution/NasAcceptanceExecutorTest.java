package com.morningtider.spk.acceptance.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus.Check;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.acceptance.execution.NasAcceptanceExecutor.Request;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceAgentMapper;
import com.morningtider.spk.device.mapper.DeviceMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

/** 使用内存 SSH 通道和临时 SPK 验证动作顺序与拒绝路径。 */
class NasAcceptanceExecutorTest {

    private static final String PREPARE =
        "PASS PREPARE\nPASS BASELINE\nPASS RECEIPT\nALLOW UPLOAD\nPASS SHA\n";
    private static final String INSTALL =
        "ALLOW INSTALL\nPASS INSTALL\nPASS VERSION\nPASS ACCOUNT\n";
    private static final String DATABASE_HELPER =
        "#!/bin/sh\n# SSPKS-DATABASE-V1\n# SSPKS-ACCEPTANCE-V1 CLEANUP\n";
    private static final String UPGRADE_CHECKS =
        PREPARE +
        "PASS BEFORE\nPASS HOLD\n" +
        INSTALL +
        "ALLOW START\nPASS SERVICE\nALLOW STOP\nPASS STOP\nALLOW START\nPASS RESTART\n" +
        "PASS HTTP\nPASS DATA\n";
    private final DeviceSshClient ssh = mock(DeviceSshClient.class);
    private final Session session = mock(Session.class);
    private final ChannelExec channel = mock(ChannelExec.class);
    private final DeviceDo row = new DeviceDo();
    private final NasAcceptanceExecutor executor = new NasAcceptanceExecutor();
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final AtomicInteger calls = new AtomicInteger();

    @TempDir
    Path temp;

    private Path file;
    private String sha;
    private String hello;
    private String id;

    @BeforeEach
    void prepare() throws Exception {
        row.setId("d1");
        row.setEnvironment("TEST");
        row.setGroupName("qa");
        row.setEnabled(true);
        row.setFingerprint("pinned-test-key");
        row.setCiphertext("secret-test-value");
        row.setUsername("test-login");
        row.setTimeoutSeconds(5);
        file = temp.resolve("sample.spk");
        writeSpk();
        id = UUID.randomUUID().toString();
        try (InputStream helper = new ClassPathResource("acceptance/execute.py").getInputStream()) {
            hello = "HELLO " + DigestUtils.sha256Hex(helper) + "\n";
        }
        ReflectionTestUtils.setField(executor, "ssh", ssh);
        when(ssh.openTrustedSession(row)).thenReturn(session);
        when(session.openChannel("exec")).thenReturn(channel);
        when(channel.getOutputStream()).thenReturn(bytes);
        when(channel.isClosed()).thenReturn(true);
        when(channel.getExitStatus()).thenReturn(0);
    }

    private void writeSpk(String... helpers) throws IOException {
        try (TarArchiveOutputStream archive = new TarArchiveOutputStream(Files.newOutputStream(file))) {
            add(archive,
                "INFO",
                "package=\"Demo\"\nversion=\"2.0-3\"\narch=\"noarch\"\n");
            add(archive, "package.tgz", "sample payload");
            for (String helper : helpers) {
                add(archive, "./scripts/sspks-upgrade", helper);
            }
        }
        sha = DigestUtils.sha256Hex(Files.readAllBytes(file));
    }

    private void add(TarArchiveOutputStream archive,
        String name,
        String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        archive.putArchiveEntry(entry);
        archive.write(data);
        archive.closeArchiveEntry();
    }

    private void response(String text) throws IOException {
        when(channel.getInputStream()).thenReturn(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    private Request install() {
        AcceptancePolicy policy = new AcceptancePolicy("d1",
            null,
            "INSTALL",
            null,
            120,
            false,
            null,
            null,
            List.of(),
            false,
            false);
        return new Request(row, policy, file, "Demo", "2.0-3", sha, id);
    }

    private Request upgrade(String path, String http) {
        AcceptancePolicy policy = new AcceptancePolicy(null,
            "qa",
            "UPGRADE",
            "1.0-2",
            120,
            true,
            8123,
            http,
            List.of(path),
            true,
            true);
        return new Request(row, policy, file, "Demo", "2.0-3", sha, id);
    }

    @Test
    void validatesPolicyBeforeQueueingAndBeforeConnecting() {
        assertThat(install().policy().valid()).isTrue();
        assertThat(upgrade("a".repeat(240), "/health").policy().valid()).isTrue();
        assertThat(upgrade("a".repeat(241), "/health").policy().valid()).isFalse();
        for (String invalid : List.of(" ", "group\n", "x".repeat(129))) {
            assertThat(new AcceptancePolicy(null,
                    invalid,
                    "INSTALL",
                    null,
                    120,
                    false,
                    null,
                    null,
                    List.of(),
                    false,
                    false).valid()).isFalse();
        }
        assertThat(new AcceptancePolicy("id",
                "group",
                "INSTALL",
                null,
                120,
                false,
                null,
                null,
                List.of(),
                false,
                false).valid()).isFalse();
        assertThat(new AcceptancePolicy("id",
                null,
                "UPGRADE",
                "invalid",
                120,
                false,
                null,
                null,
                List.of("config"),
                false,
                false).valid()).isFalse();
        assertThat(new AcceptancePolicy("id",
                null,
                "UPGRADE",
                "1.0",
                120,
                false,
                null,
                null,
                List.of(),
                false,
                false).valid()).isFalse();
    }

    @Test
    void rejectsInvalidScopeInputsAndWrongArtifactsWithoutConnecting() throws Exception {
        Request request = install();
        for (Request invalid : List.of(upgrade("../etc", "/health"),
            upgrade("data/private", "//other"),
            upgrade("config", "/read?q=secret"),
            upgrade(".sspks-acceptance", "/"),
            new Request(row, request.policy(), file, "Other", "2.0-3", sha, id),
            new Request(row, request.policy(), file, "Demo", "3.0-4", sha, id),
            new Request(row,
                request.policy(),
                file,
                "Demo",
                "2.0-3",
                "0".repeat(64),
                id))) {
            assertThat(executor.execute(invalid, calls::incrementAndGet))
                .extracting(Check::verdict)
                .containsExactly("BLOCKED");
        }
        row.setEnvironment("PRODUCTION");
        assertThat(executor.execute(request, calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsExactly("BLOCKED");
        row.setEnvironment("TEST");
        row.setFingerprint(null);
        assertThat(executor.review(request))
            .extracting(Check::verdict)
            .containsExactly("BLOCKED");
        row.setFingerprint("fingerprint");
        row.setGroupName("wrong-group");
        assertThat(executor.execute(upgrade("data", "/"), calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsExactly("BLOCKED");
        Files.writeString(file, "changed");
        assertThat(executor.execute(request, calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsExactly("BLOCKED");
        verify(ssh, never()).openTrustedSession(row);
        assertThat(calls).hasValue(0);
    }

    @Test
    void authorizesEachMutationAndSendsTheVerifiedFileOnly() throws Exception {
        response(hello +
                UPGRADE_CHECKS +
                "PASS MENU\nALLOW CLEANUP\nPASS BACKUP\nEND\n");
        List<Check> checks = executor.execute(upgrade("database/sentinel.txt", "/health"),
            calls::incrementAndGet);
        assertThat(checks)
            .hasSize(16)
            .extracting(Check::verdict)
            .containsOnly("PASS");
        assertThat(calls).hasValue(6);
        String sent = bytes.toString(StandardCharsets.ISO_8859_1);
        assertThat(sent).doesNotContain("test-login",
            "secret-test-value",
            temp.toString());
        assertThat(sent.substring(sent.indexOf('\n') + 1)).isEqualTo("OK\n" +
                Files.readString(file, StandardCharsets.ISO_8859_1) +
                "OK\n".repeat(5));
        verify(channel).setCommand("sudo -n -- /usr/local/sbin/sspks-acceptance");
        verify(session).disconnect();
    }

    @Test
    void firstInstallMayBeRunningAfterDsmInstall() throws Exception {
        response(hello + PREPARE + INSTALL + "PASS SERVICE\nEND\n");
        assertThat(executor.execute(install(), calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsOnly("PASS");
        assertThat(calls).hasValue(2);
    }

    @Test
    void databaseMarkerRequiresEvidenceBeforeFirstInstallCanPass() throws Exception {
        writeSpk(DATABASE_HELPER);
        String prefix = hello + PREPARE + INSTALL + "PASS SERVICE\n";
        for (String ending : List.of("END\n",
            "PASS DATAB",
            "PASS BACKUP\nEND\n")) {
            response(prefix + ending);
            assertThat(executor
                    .execute(install(), calls::incrementAndGet)
                    .getLast()
                    .verdict()).isEqualTo("UNKNOWN");
        }
        response(prefix + "PASS DATABASE\nEND\n");
        List<Check> checks = executor.execute(install(),
            calls::incrementAndGet);
        assertThat(checks).extracting(Check::verdict).containsOnly("PASS");
        assertThat(checks).extracting(Check::item).contains("数据库样本");
    }

    @Test
    void databaseMarkerPreventsCleanupWithoutSuccessfulEvidence() throws Exception {
        writeSpk(DATABASE_HELPER);
        Request job = upgrade("database/sentinel.txt", "/health");
        String finish = "PASS MENU\nALLOW CLEANUP\nPASS BACKUP\nEND\n";
        for (String invalid : List.of(finish,
            "BLOCKED DATABASE\n" + finish,
            "PASS DATABASE\nPASS DATABASE\n" + finish,
            "PASS MENU\nPASS BACKUP\nEND\n")) {
            calls.set(0);
            response(hello + UPGRADE_CHECKS + invalid);
            assertThat(executor
                    .execute(job, calls::incrementAndGet)
                    .getLast()
                    .verdict()).isEqualTo("UNKNOWN");
            assertThat(calls).hasValue(5);
        }
        calls.set(0);
        response(hello + UPGRADE_CHECKS + "PASS DATABASE\n" + finish);
        assertThat(executor.execute(job, calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsOnly("PASS");
        assertThat(calls).hasValue(6);
    }

    @Test
    void rejectsUndeclaredDatabaseEvidenceAndAmbiguousUpgradeScripts() throws Exception {
        writeSpk("#!/bin/sh\n# SSPKS-ACCEPTANCE-V1 NONE\n");
        response(hello + PREPARE + INSTALL + "PASS SERVICE\nPASS DATABASE\nEND\n");
        assertThat(executor
                .execute(install(), calls::incrementAndGet)
                .getLast()
                .verdict()).isEqualTo("UNKNOWN");
        writeSpk(DATABASE_HELPER, "#!/bin/sh\n");
        calls.set(0);
        response(hello + PREPARE + INSTALL + "PASS SERVICE\nEND\n");
        assertThat(executor
                .execute(install(), calls::incrementAndGet)
                .getLast()
                .verdict()).isEqualTo("UNKNOWN");
        assertThat(calls).hasValue(1);
    }

    @Test
    void unknownOrInterruptedOutputNeverGrantsApprovalOrDisclosesLogs() throws Exception {
        for (String script : List.of("HELLO obsolete\n",
            hello + "ALLOW INSTALL\n",
            hello + "PASS SERVICE\n" + PREPARE + INSTALL + "END\n",
            hello + "END\n",
            hello + PREPARE + "ALLOW INSTALL\n",
            hello + PREPARE + INSTALL + "ALLOW CLEANUP\n",
            hello +
                PREPARE +
                INSTALL +
                "PASS SERVICE\nPASS password-secret\nEND\n")) {
            response(script);
            List<Check> checks = executor.execute(install(),
                calls::incrementAndGet);
            assertThat(checks.getLast().verdict()).isEqualTo("UNKNOWN");
            assertThat(checks.toString()).doesNotContain("password-secret");
        }
        when(ssh.openTrustedSession(row)).thenThrow(new DeviceException(DeviceErrorCode.MISMATCH));
        assertThat(executor.execute(install(), calls::incrementAndGet))
            .extracting(Check::verdict)
            .containsOnly("UNKNOWN");
    }

    @Test
    void interruptedReviewCannotWrite() throws Exception {
        response(hello +
                "PASS PREPARE\nPASS RECEIPT\nPASS VERSION\nPASS ACCOUNT\nPASS SERVICE\nEND\n");
        assertThat(executor.review(install()))
            .extracting(Check::verdict)
            .contains("UNKNOWN", "PASS");
        response(hello + PREPARE);
        assertThat(executor.review(install()).getLast().verdict()).isEqualTo("UNKNOWN");
        assertThat(bytes.toString(StandardCharsets.UTF_8))
            .contains("\"review\":true")
            .doesNotContain("OK\n", "sample payload");
    }

    @Test
    void cancellationBeforeInstallationPropagatesToQueue() throws Exception {
        response(hello + PREPARE + INSTALL + "PASS SERVICE\nEND\n");
        assertThatThrownBy(() ->
            executor.execute(install(), () -> {
                if (calls.incrementAndGet() == 2) throw new IllegalStateException("cancel");
            }))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("cancel");
        assertThat(bytes.toString(StandardCharsets.ISO_8859_1)).endsWith(Files.readString(file, StandardCharsets.ISO_8859_1));
        verify(channel).disconnect();
        verify(session).disconnect();
    }

    @Test
    void agentIsExplicitlyBoundAndUsesTheSameApprovalSequence() throws Exception {
        AgentBridge bridge = new AgentBridge();
        DeviceMapper devices = mock(DeviceMapper.class);
        DeviceAgentMapper records = mock(DeviceAgentMapper.class);
        DeviceAgentDo binding = new DeviceAgentDo();
        binding.setTokenDigest("proof");
        when(devices.selectById("d1")).thenReturn(row);
        when(records.selectById("d1")).thenReturn(binding);
        ReflectionTestUtils.setField(bridge, "devices", devices);
        ReflectionTestUtils.setField(bridge, "records", records);
        ReflectionTestUtils.setField(bridge, "json", new ObjectMapper());
        ReflectionTestUtils.setField(bridge, "enabled", "");
        assertThatThrownBy(() -> bridge.binding(row)).isInstanceOf(AcceptanceException.class);
        ReflectionTestUtils.setField(bridge, "enabled", "d1,d2");
        row.setFingerprint(null);
        row.setUsername(null);
        row.setCiphertext(null);
        row.setEnvironment("PRODUCTION");
        assertThatThrownBy(() -> bridge.binding(row)).isInstanceOf(AcceptanceException.class);
        row.setEnvironment("TEST");
        ReflectionTestUtils.setField(executor, "bridge", bridge);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<List<Check>> running = pool.submit(() ->
                executor.execute(install(), calls::incrementAndGet));
            try {
                String ticket = ticket(bridge, "EXECUTE");
                assertThatThrownBy(() ->
                    exchange(bridge, ticket, 2, hello)).isInstanceOf(AcceptanceException.class);
                assertThatThrownBy(() ->
                    exchange(bridge, id, 1, hello)).isInstanceOf(AcceptanceException.class);
                assertThat(new String(exchange(bridge, ticket, 1, hello),
                        StandardCharsets.UTF_8)).contains(sha, id);
                assertThatThrownBy(() ->
                    exchange(bridge, ticket, 1, hello)).isInstanceOf(AcceptanceException.class);
                ByteArrayOutputStream expected = new ByteArrayOutputStream();
                expected.write("OK\n".getBytes(StandardCharsets.UTF_8));
                expected.write(Files.readAllBytes(file));
                assertThat(exchange(bridge,
                        ticket,
                        2,
                        PREPARE.replace("PASS SHA\n", ""))).isEqualTo(expected.toByteArray());
                assertThat(exchange(bridge, ticket, 3, "PASS SHA\nALLOW INSTALL\n")).isEqualTo("OK\n".getBytes(StandardCharsets.UTF_8));
                exchange(bridge,
                    ticket,
                    4,
                    "PASS INSTALL\nPASS VERSION\nPASS ACCOUNT\nPASS SERVICE\nEND\n");
                assertThat(running.get(5, TimeUnit.SECONDS))
                    .isNotEmpty()
                    .allMatch(c -> "PASS".equals(c.verdict()));
                assertThat(calls.get()).isEqualTo(2);
                verify(ssh, never()).openTrustedSession(row);
            } finally {
                running.cancel(true);
            }
            Future<Map<String, String>> paths = pool.submit(() ->
                bridge.probe(row, "Demo", List.of("data")));
            try {
                exchange(bridge, ticket(bridge, "PATHS"), 1, "DIRECTORY\n");
                assertThat(paths.get(5, TimeUnit.SECONDS)).containsEntry("data",
                    "DIRECTORY");
            } finally {
                paths.cancel(true);
            }
        }
    }

    private String ticket(AgentBridge bridge, String action) throws Exception {
        for (int i = 0; i < 500; i++) {
            byte[] result = exchange(bridge, null, 0, null);
            if (result.length > 0) {
                JsonNode offer = new ObjectMapper().readTree(result);
                assertThat(offer.path("action").asText()).isEqualTo(action);
                return offer.path("ticket").asText();
            }
            Thread.sleep(5);
        }
        throw new AssertionError("没有收到测试机任务");
    }

    private byte[] exchange(AgentBridge bridge,
        String ticket,
        int step,
        String lines) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        bridge.accept("d1",
            "proof",
            new AgentBridge.Step(ticket, step, lines),
            output);
        return output.toByteArray();
    }
}

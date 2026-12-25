package com.morningtider.spk.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.Session;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.device.component.AgentCredential;
import com.morningtider.spk.device.component.DeviceSshClient;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceInventoryDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceAgentService;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.service.PreflightService;
import com.morningtider.spk.terminal.dto.TerminalDto;
import com.morningtider.spk.terminal.exception.TerminalException;
import com.morningtider.spk.terminal.service.TerminalService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/** 真实管理员密码校验、数据库、设备绑定和临时制品，替换远端 SSH 传输。 */
@SpringBootTest(properties = {
        "SPK_DEFAULT_WORKFLOW_ONLY=false",
        "platform.admin-password=temporary-terminal-password",
        "platform.upstream.workflow-runner.enabled=false",
        "platform.upstream.check-cron=-",
        "SPK_DEVICE_MASTER_KEY=dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
    })
@Transactional
class TerminalFlowTest {

    private static final String FINGERPRINT = "SHA256:" + "D".repeat(43);

    @TempDir
    static Path temp;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry config) {
        config.add("spring.datasource.url",
            () -> "jdbc:sqlite:" + temp.resolve("shell.db"));
        config.add("platform.storage", () -> temp.resolve("spk").toString());
        config.add("SPK_BUILD_DEPENDENCY_ARCHIVES", () ->
            temp.resolve("dependencies").toString());
        config.add("SPK_BUILD_IMAGE_ARCHIVES", () ->
            temp.resolve("images").toString());
    }

    @Resource
    private TerminalService terminals;

    @Resource
    private DeviceService devices;

    @Resource
    private PreflightService preflight;

    @Resource
    private PackageStore store;

    @Resource
    private DeviceAgentService agents;

    @MockitoBean
    private DeviceSshClient ssh;

    private final MockHttpSession browser = new MockHttpSession();
    private final Session remote = mock(Session.class);
    private final ChannelShell channel = mock(ChannelShell.class);
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
    private final DeviceInputDto config = new DeviceInputDto("示例",
        "PRODUCTION",
        "",
        "device.invalid",
        "",
        22,
        "tester",
        "PASSWORD",
        10,
        true,
        0,
        "sample-credential");
    private String id;

    @Resource
    private JdbcTemplate db;

    @BeforeEach
    void setup() throws Exception {
        DeviceDto created = devices.save(null, config);
        id = created.id();
        when(ssh.probe(any())).thenReturn(new DeviceProbeDto(config.host(), FINGERPRINT, 1L, false));
        devices.trust(id, FINGERPRINT);
        when(ssh.openTrustedSession(any())).thenReturn(remote);
        when(remote.getHost()).thenReturn(config.host());
        when(remote.openChannel("shell")).thenReturn(channel);
        when(channel.getOutputStream()).thenReturn(sent);
        when(channel.getInputStream()).thenReturn(new ByteArrayInputStream("你好".getBytes(StandardCharsets.UTF_8)));
    }

    private TerminalDto open(String password, boolean production) {
        return open(browser, password, production);
    }

    private TerminalDto open(MockHttpSession login,
        String password,
        boolean production) {
        return terminals.open(login,
            "admin",
            id,
            new TerminalDto.Authorization(password,
                config.host(),
                config.username(),
                22,
                config.environment(),
                FINGERPRINT,
                production));
    }

    @Test
    void productionRequiresSeparateConsentAndPassword() {
        assertThrows(TerminalException.class, () ->
            open("temporary-terminal-password", false));
        assertThrows(TerminalException.class, () ->
            open("invalid-password", true));
        assertEquals(2, terminals.history(id).size());
        assertEquals("DENIED", terminals.history(id).getFirst().outcome());
    }

    @Test
    void bindsBrowserKeepsUtf8ResizesAndLogsOut() throws Exception {
        TerminalDto shell = open("temporary-terminal-password", true);
        assertThrows(TerminalException.class, () ->
            terminals.exchange(new MockHttpSession(),
                "admin",
                id,
                shell.id(),
                80,
                24,
                ""));
        assertThrows(TerminalException.class, () ->
            terminals.exchange(browser, "another", id, shell.id(), 80, 24, ""));
        TerminalDto response = terminals.exchange(browser,
            "admin",
            id,
            shell.id(),
            120,
            42,
            "示例\u0003");
        assertEquals("你好",
            new String(response.output(), StandardCharsets.UTF_8));
        assertEquals("示例\u0003", sent.toString(StandardCharsets.UTF_8));
        verify(channel).setPtySize(120, 42, 0, 0);
        browser.invalidate();
        verify(remote).disconnect();
        assertEquals("LOGOUT", terminals.history(id).getFirst().outcome());
        assertFalse(terminals.history(id).toString().contains("示例"));
        assertFalse(terminals.history(id).toString().contains(shell.id()));
    }

    @Test
    void oldLogoutAfterRevocationDoesNotTerminateNewShell() {
        TerminalDto first = open("temporary-terminal-password", true);
        terminals.revoke(id, terminals.history(id).getFirst().id(), "admin");
        MockHttpSession secondLogin = new MockHttpSession();
        TerminalDto second = open(secondLogin,
            "temporary-terminal-password",
            true);
        assertThrows(TerminalException.class, () ->
            terminals.exchange(browser,
                "admin",
                id,
                first.id(),
                80,
                24,
                "input"));
        browser.invalidate();
        assertFalse(terminals
                .exchange(secondLogin, "admin", id, second.id(), 80, 24, "")
                .ended());
        terminals.close(secondLogin, "admin", id, second.id());
        secondLogin.invalidate();
        assertEquals("CLOSED", terminals.history(id).getFirst().outcome());
        assertEquals("REVOKED", terminals.history(id).getLast().outcome());
    }

    @Test
    void credentialChangesAndRevocationEndSession() {
        TerminalDto shell = open("temporary-terminal-password", true);
        devices.save(id, config);
        verify(remote).disconnect();
        assertThrows(TerminalException.class, () ->
            terminals.exchange(browser, "admin", id, shell.id(), 80, 24, ""));
        assertEquals("REVOKED", terminals.history(id).getFirst().outcome());
        TerminalDto second = open("temporary-terminal-password", true);
        terminals.revoke(id, terminals.history(id).getFirst().id(), "admin");
        assertThrows(TerminalException.class, () ->
            terminals.exchange(browser, "admin", id, second.id(), 80, 24, ""));
    }

    @Test
    void agentPreflightNeverOpensSshEvenOnFailure() throws Exception {
        String proof = AgentCredential.digest(agents.issue(id).code());
        String digest = AgentCredential.digest("temporary-test-agent");
        agents.pair(id, proof, digest);
        long sampleTime = System.currentTimeMillis() - 1500;
        agents.report(id,
            digest,
            List.of("heartbeat", "inventory-v1"),
            sampleTime,
            "DSM|synology_geminilake_920+|7.2-66666\nSPACE|65536\nPORTS|1\nEND\n");
        SpkArtifactDto artifact = artifact("1.0-3", "x86_64");
        PreflightDto report = preflight.check(id,
            artifact.getId(),
            PreflightService.Channel.AGENT);
        assertEquals(PreflightDto.Verdict.PASS, report.verdict());
        assertTrue(preflight
                .recent(id)
                .getFirst()
                .checks()
                .stream()
                .anyMatch(c -> c.expected().equals("AGENT")));
        assertEquals(sampleTime, report.sampledAt());
        assertEquals(sampleTime,
            preflight
                .check(id, artifact.getId(), PreflightService.Channel.AGENT)
                .sampledAt());
        agents.revoke(id);
        assertThrows(DeviceException.class, () ->
            preflight.check(id,
                artifact.getId(),
                PreflightService.Channel.AGENT));
        verify(ssh, never()).inventory(any());
        verify(ssh, never()).checkPaths(any(), any(), any());
    }

    @Test
    void previewUsesRealFileLatestCompatibleVersionAndBoundedHistory() throws Exception {
        when(ssh.inventory(any())).thenReturn(new DeviceInventoryDto(config.host(),
                new DeviceSnapshotDto("synology_geminilake_920+",
                    "geminilake",
                    "7.2-66666",
                    67108864L,
                    List.of(),
                    List.of())));
        SpkArtifactDto artifact = artifact("1.0-3", "x86_64");
        artifact("2.0-1", "armv8");
        devices.sync(id);
        assertEquals(List.of(artifact.getId()),
            preflight
                .candidates(id)
                .stream()
                .map(SpkArtifactDto::getId)
                .toList());
        for (int i = 0; i < 21; i++) {
            PreflightDto report = preflight.check(id, artifact.getId());
            assertEquals(PreflightDto.Verdict.PASS,
                report.verdict(),
                report::toString);
            assertEquals(artifact.getSha256(), report.sha256());
        }
        assertEquals(20, preflight.recent(id).size());
        devices.delete(id);
        assertThrows(RuntimeException.class, () -> preflight.recent(id));
    }

    @Test
    void transitiveDependenciesDetectCyclesIncompatibleBinariesAndVersionConflicts() throws Exception {
        when(ssh.inventory(any())).thenReturn(new DeviceInventoryDto(config.host(),
                new DeviceSnapshotDto("synology_geminilake_920+",
                    "geminilake",
                    "7.2-66666",
                    67108864L,
                    List.of(),
                    List.of(new DevicePackageDto("runtime",
                            "runtime",
                            "1.0",
                            "RUNNING",
                            List.of())))));
        SpkArtifactDto root = artifact("example",
            "2.0",
            "x86_64",
            "runtime>=1.0:missing:runtime>=2.0:wrong");
        artifact("runtime", "1.0", "x86_64", "example");
        artifact("wrong", "1.0", "armv8", "");
        PreflightDto report = preflight.check(id, root.getId());
        assertEquals(PreflightDto.Verdict.BLOCKED, report.verdict());
        String evidence = report.checks().toString();
        for (String detail : List.of("example → runtime → example",
            "循环依赖",
            "平台无此依赖",
            "不支持目标架构",
            "无满足全部版本约束")) {
            assertTrue(evidence.contains(detail), evidence);
        }
    }

    private SpkArtifactDto artifact(String version,
        String arch) throws Exception {
        return artifact("test-service", version, arch, "");
    }

    private SpkArtifactDto artifact(String packageId,
        String version,
        String arch,
        String dependencies) throws Exception {
        String info =
            "package=\"" +
            packageId +
            "\"\nversion=\"" +
            version +
            "\"\narch=\"" +
            arch +
            "\"\nos_min_ver=\"7.0-40000\"\n";
        if (!dependencies.isEmpty()) info +=
            "install_dep_packages=\"" + dependencies + "\"\n";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(payload)) {
            gzip.write(new byte[1024]);
        }
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            for (String name : List.of("INFO", "package.tgz")) {
                byte[] content = name.equals("INFO")
                    ? info.getBytes(StandardCharsets.UTF_8)
                    : payload.toByteArray();
                TarArchiveEntry entry = new TarArchiveEntry(name);
                entry.setSize(content.length);
                tar.putArchiveEntry(entry);
                tar.write(content);
                tar.closeArchiveEntry();
            }
        }
        SpkArtifactDto artifact = store.upload(new MockMultipartFile("file", bytes.toByteArray()));
        store.state(artifact.getId(), "APPROVED", "admin");
        if (dependencies.isEmpty()) {
            store.state(artifact.getId(), "PUBLISHED", "admin");
        } else {
            // 模拟启用发布拦截前已经存在的坏依赖图。
            assertThrows(ArtifactException.class, () ->
                store.state(artifact.getId(), "PUBLISHED", "admin"));
            db.update("UPDATE spk_artifacts SET state='PUBLISHED' WHERE id=?",
                artifact.getId());
        }
        return artifact;
    }
}

package com.morningtider.spk.device.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import com.morningtider.spk.device.dto.DeviceResourcesDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 核对 SSH 密钥、采集协议及失败时的拒绝行为。测试不访问网络。
 */
class DsmInventoryTest {

    private static final String SAMPLE = """
    DSM|synology_rtd1296_220j|7.2-64570
    SPACE|108000
    TCP|1F90|101
    TCP|1F91|101
    TCP|1F91|102
    TCP|1F92|0
    PORTS|1
    PKG|one|名称|1.0-5|RUNNING|101
    PKG|two|名称|1.0-4|STOPPED|102
    PKG|three||1.0-1|UNKNOWN|
    END
    """;

    @Test
    void onlyUnambiguousOwnershipIsAttributed() {
        DeviceSnapshotDto snapshot = DsmInventory.parse(SAMPLE);
        assertNull(snapshot.resources());
        assertEquals("rtd1296", snapshot.architecture());
        assertEquals("synology_rtd1296_220j", snapshot.model());
        assertEquals("7.2-64570", snapshot.dsmVersion());
        assertEquals(110592000L, snapshot.freeBytes());
        assertEquals(List.of(8080, 8081, 8082), snapshot.ports());
        assertEquals(List.of(8080), snapshot.packages().getFirst().ports());
        assertEquals(List.of(), snapshot.packages().get(1).ports());
        assertNull(snapshot.packages().getLast().ports());
        assertEquals("three", snapshot.packages().getLast().name());
        assertNull(DsmInventory.parse(SAMPLE.replace("STOPPED|102", "STOPPED|101"))
                .packages()
                .getFirst()
                .ports());
        assertNull(DsmInventory.parse(SAMPLE.replace("PORTS|1", "PORTS|0")).ports());
        assertNull(DsmInventory.parse(SAMPLE.replace("SPACE|108000", "SPACE|")).freeBytes());
    }

    @Test
    void runsTheSharedCollectorAgainstAnIsolatedDsmFileTree(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("var/packages"));
        Files.createDirectories(root.resolve("etc.defaults"));
        Files.createDirectories(root.resolve("proc/net"));
        Files.writeString(root.resolve("etc.defaults/synoinfo.conf"),
            "unique=synology_rtd1296_220j\n");
        Files.writeString(root.resolve("etc.defaults/VERSION"),
            "majorversion=7\nminorversion=2\nbuildnumber=64570\n");
        Files.writeString(root.resolve("proc/net/tcp"), "sl local_address\n");
        Files.writeString(root.resolve("proc/stat"),
            "cpu 100 0 50 840 10 0 0 0 10 0\n");
        Files.writeString(root.resolve("proc/meminfo"),
            "MemTotal: 8192 kB\nMemAvailable: 1024 kB\n");
        Files.writeString(root.resolve("proc/loadavg"),
            "1.25 0.8 0.5 1/90 42\n");
        Files.writeString(root.resolve("proc/uptime"), "12345.05 0.00\n");
        String script = new ClassPathResource("device/inventory.sh")
            .getContentAsString(StandardCharsets.UTF_8)
            .replace("/etc.defaults/", "./etc.defaults/")
            .replace("/var/packages", "./var/packages")
            .replace("/volume[0-9]", "./volume[0-9]")
            .replace("/proc/", "./proc/");
        DeviceSnapshotDto live = runScript(root,
            script.replace("before=$(cpu_ticks)",
                "before=$(cpu_ticks)\necho 'cpu 130 0 70 880 20 0 0 0 40 0' > ./proc/stat"));
        assertEquals(new DeviceResourcesDto(50.0, 8388608L, 1048576L, 1.25, 12345L),
            live.resources());
        Files.writeString(root.resolve("proc/meminfo"),
            "MemTotal: 8192 kB\nMemFree: 1024 kB\n");
        DeviceResourcesDto partial = runScript(root, script).resources();
        assertNull(partial.cpuPercent());
        assertNull(partial.memoryAvailableBytes());
        assertEquals(8388608L, partial.memoryTotalBytes());
        assertEquals(new DeviceResourcesDto(null, null, null, null, null),
            runScript(root, script.replace("./proc/", "./absent/")).resources());
    }

    private DeviceSnapshotDto runScript(Path root,
        String script) throws Exception {
        Process process = new ProcessBuilder("/bin/sh", "-c", script)
            .directory(root.toFile())
            .start();
        String output = new String(process.getInputStream().readAllBytes(),
            StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor());
        return DsmInventory.parse(output);
    }

    @Test
    void distinguishesUnavailableResourcesFromZeroAndRejectsDuplicateRows() {
        String zero = "RESOURCES|0|8000|0|0.00|0\n";
        assertEquals(new DeviceResourcesDto(0.0, 8192000L, 0L, 0.0, 0L),
            DsmInventory.parse(SAMPLE.replace("END", zero + "END")).resources());
        DeviceResourcesDto broken = DsmInventory.parse(SAMPLE.replace("END", "RESOURCES|101|4096|8192|NaN|-1\nEND")).resources();
        assertEquals(new DeviceResourcesDto(null, 4194304L, null, null, null),
            broken);
        assertThrows(DeviceException.class, () ->
            DsmInventory.parse(SAMPLE.replace("END", zero + zero + "END")));
        assertThrows(DeviceException.class, () ->
            DsmInventory.parse(SAMPLE.replace("END", "RESOURCES|1|2\nEND")));
    }

    @Test
    void rejectsPartialOrInvalidInventories() {
        for (String invalid : List.of(SAMPLE.replace("END", ""),
            SAMPLE.replace("1F90", "123Z"),
            SAMPLE.replace("two", "one"),
            SAMPLE.replace("synology_", ""),
            SAMPLE.replace("108000", String.valueOf(Long.MAX_VALUE)))) {
            assertThrows(DeviceException.class, () ->
                DsmInventory.parse(invalid));
        }
    }

    @Test
    void acceptsOnlyRelativeDataPaths() {
        List<String> paths = List.of("settings/main.db", "state");
        assertEquals("set -- 'suite' 'settings/main.db' 'state'\n",
            DsmInventory.pathRequest("suite", paths));
        assertEquals("FILE",
            DsmInventory.parsePaths(paths, "FILE\nDIRECTORY\n").get("settings/main.db"));
        for (String path : List.of("..",
            "./x",
            "a/../b",
            "/abs",
            "a/",
            "a//b",
            "a\nb",
            "a'",
            "a*",
            "a;",
            "a\\b")) {
            assertThrows(DeviceException.class, () ->
                DsmInventory.pathRequest("suite", List.of(path)));
        }
        assertThrows(DeviceException.class, () ->
            DsmInventory.pathRequest("../suite", paths));
        assertThrows(DeviceException.class, () ->
            DsmInventory.parsePaths(paths, "FILE\n"));
    }

    @Test
    void pinIsMandatoryAndCannotChangeWhenSwitchingHost() {
        byte[] key = "abc".getBytes(StandardCharsets.UTF_8);
        DeviceHostKeys first = new DeviceHostKeys(null);
        assertEquals(HostKeyRepository.NOT_INCLUDED,
            first.check("primary", key));
        assertEquals("SHA256:ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0",
            first.fingerprint());
        DeviceHostKeys saved = new DeviceHostKeys(first.fingerprint());
        assertEquals(HostKeyRepository.OK, saved.check("secondary", key));
        assertEquals(HostKeyRepository.CHANGED,
            saved.check("secondary", new byte[] { 1, 2, 3 }));
        for (DeviceErrorCode failure : List.of(DeviceErrorCode.MISMATCH,
            DeviceErrorCode.AUTH,
            DeviceErrorCode.FORBIDDEN)) {
            assertFalse(DeviceSshClient.canFallback(new DeviceException(failure)));
        }
        assertTrue(DeviceSshClient.canFallback(new DeviceException(DeviceErrorCode.TIMEOUT)));
    }

    @Test
    void keyIsRequiredAndGeneratedPrivateKeyCanBeEncrypted() throws Exception {
        DeviceCredentials credentials = new DeviceCredentials();
        ReflectionTestUtils.setField(credentials, "masterKey", "");
        assertEquals(DeviceErrorCode.KEY.getCode(),
            assertThrows(DeviceException.class, () ->
                credentials.encrypt("12345678", "PASSWORD", "test-input")).getErrorCode());
        ReflectionTestUtils.setField(credentials, "masterKey", "f".repeat(64));
        KeyPair key = KeyPair.genKeyPair(new JSch(), KeyPair.RSA, 2048);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            key.writePrivateKey(bytes);
            String encrypted = credentials.encrypt("1234567890abcdef",
                "PRIVATE_KEY",
                bytes.toString(StandardCharsets.UTF_8));
            assertFalse(encrypted.contains("PRIVATE KEY"));
        } finally {
            key.dispose();
        }
    }
}

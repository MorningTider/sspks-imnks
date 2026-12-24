package com.morningtider.spk.device.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.KeyPair;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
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

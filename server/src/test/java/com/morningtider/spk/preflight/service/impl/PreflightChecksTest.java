package com.morningtider.spk.preflight.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.build.dto.BuildUpgradePolicyDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.dto.PreflightDto.Verdict;
import com.morningtider.spk.preflight.service.impl.PackageRequirements.Rule;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 合成设备与通用 SPK 的预检场景。 */
class PreflightChecksTest {

    private final Map<String, String> info = new HashMap<>(Map.of("package",
            "new-service",
            "version",
            "2.1-3",
            "arch",
            "x86_64",
            "os_min_ver",
            "7.2-60000",
            "adminport",
            "8173"));
    private final BuildUpgradePolicyDto policy = BuildUpgradePolicyDto.restore("state",
        null,
        null,
        """
        {"checkPorts":[8173],"conflictPackages":["old-service"],"migrationMarker":"migrated",
        "lifecycle":{"minimumFreeMiB":10,"minimumVersion":"2.0-3","persistentPaths":["state"]}}
        """);
    private final DevicePackageDto current = new DevicePackageDto("new-service",
        "同名服务",
        "2.0-4",
        "RUNNING",
        List.of(8173));
    private final DevicePackageDto other = new DevicePackageDto("old-service",
        "同名服务",
        "2.1-2",
        "RUNNING",
        List.of(8173));

    private PreflightChecks fixture(List<DevicePackageDto> packages,
        Long capacity,
        List<Integer> ports,
        String status,
        long age) {
        SpkArtifactDto artifact = new SpkArtifactDto();
        artifact.setPackageId("new-service");
        artifact.setVersion("2.1-3");
        artifact.setSizeBytes(4096L);
        artifact.setSha256("a".repeat(64));
        DeviceSnapshotDto snapshot = new DeviceSnapshotDto("synology_geminilake_920+",
            "geminilake",
            "7.2-60001",
            capacity,
            ports,
            packages);
        long sampled = System.currentTimeMillis() - age;
        DeviceDto device = new DeviceDto("test",
            "测试设备",
            "TEST",
            "",
            "example.invalid",
            "",
            22,
            "user",
            "PASSWORD",
            10,
            true,
            0,
            true,
            "fingerprint",
            sampled,
            sampled,
            status,
            null,
            null,
            1L,
            snapshot,
            1L);
        return new PreflightChecks(artifact, info, device, policy);
    }

    private PreflightDto check(List<DevicePackageDto> packages,
        Map<String, String> paths) {
        return fixture(packages,
            15728640L,
            List.of(8173),
            "ONLINE",
            0).evaluate("revision", true, List.of(), p -> paths);
    }

    @Test
    void pathTimeoutPreservesOtherResultsButIdentityErrorsAbort() {
        PreflightDto result = fixture(List.of(current),
            15728640L,
            List.of(8173),
            "ONLINE",
            0).evaluate("revision", true, List.of(), paths -> {
            throw new DeviceException(DeviceErrorCode.TIMEOUT);
        });
        assertEquals(Verdict.UNKNOWN, result.verdict());
        assertTrue(result
                .checks()
                .stream()
                .anyMatch(c ->
                        c.item().equals("制品身份") &&
                        c.verdict() == Verdict.PASS));
        assertTrue(result
                .checks()
                .stream()
                .anyMatch(c ->
                    c.actual().equals(DeviceErrorCode.TIMEOUT.getMessage())));
        for (DeviceErrorCode error : List.of(DeviceErrorCode.CHANGED,
            DeviceErrorCode.MISMATCH)) {
            assertThrows(DeviceException.class, () ->
                fixture(List.of(current),
                    15728640L,
                    List.of(8173),
                    "ONLINE",
                    0).evaluate("revision", true, List.of(), paths -> {
                    throw new DeviceException(error);
                }));
        }
    }

    @Test
    void homonymsAreFirstInstallAndPortConflict() {
        PreflightDto result = check(List.of(other), Map.of());
        assertEquals(Verdict.BLOCKED, result.verdict());
        assertTrue(result
                .checks()
                .stream()
                .anyMatch(c -> c.actual().equals("首次安装")));
        assertTrue(result
                .checks()
                .stream()
                .anyMatch(c ->
                        c.item().equals("TCP 8173") &&
                        c.actual().equals("old-service") &&
                        c.verdict() == Verdict.BLOCKED));
    }

    @Test
    void sameIdMayOwnItsPortAndUpgrade() {
        PreflightDto result = check(List.of(current),
            Map.of("state", "DIRECTORY"));
        assertEquals(Verdict.PASS, result.verdict(), result::toString);
        assertEquals("revision", result.revisionId());
        assertEquals("a".repeat(64), result.sha256());
        assertEquals(Verdict.UNKNOWN,
            check(List.of(current), Map.of()).verdict());
        assertEquals(Verdict.BLOCKED,
            check(List.of(current), Map.of("state", "FILE")).verdict());
        assertEquals(Verdict.BLOCKED,
            check(List.of(current),
                Map.of("state", "READ_ONLY_DIRECTORY")).verdict());
        assertEquals(Verdict.BLOCKED,
            check(List.of(current), Map.of("state", "UNSAFE")).verdict());
    }

    @Test
    void missingMigrationMarkerDoesNotBypassConflict() {
        DevicePackageDto stopped = new DevicePackageDto("old-service",
            "同名服务",
            "2.1-2",
            "STOPPED",
            List.of());
        assertEquals(Verdict.BLOCKED,
            check(List.of(current, stopped),
                Map.of("state", "DIRECTORY", "migrated", "MISSING")).verdict());
        assertEquals(Verdict.PASS,
            check(List.of(current, stopped),
                Map.of("state", "DIRECTORY", "migrated", "FILE")).verdict());
        assertEquals(Verdict.BLOCKED,
            check(List.of(current, other),
                Map.of("state", "DIRECTORY", "migrated", "FILE")).verdict());
    }

    @Test
    void insufficientSpaceAndIncompatibleTargetBlockInstall() {
        assertEquals(Verdict.BLOCKED,
            fixture(List.of(), 1024L, List.of(), "ONLINE", 0)
                .evaluate("r", true, List.of(), p -> fail())
                .verdict());
        info.put("arch", "armv8");
        assertEquals(Verdict.BLOCKED,
            fixture(List.of(), 15728640L, List.of(), "ONLINE", 0)
                .evaluate("r", true, List.of(), p -> fail())
                .verdict());
    }

    @Test
    void incompleteOrOldEvidenceNeverPasses() {
        assertEquals(Verdict.UNKNOWN,
            fixture(List.of(), null, null, "ONLINE", 0)
                .evaluate(null, false, List.of(), p -> fail())
                .verdict());
        assertEquals(Verdict.UNKNOWN,
            fixture(List.of(), 15728640L, List.of(), "ONLINE", 400000)
                .evaluate("r", true, List.of(), p -> fail())
                .verdict());
        assertEquals(Verdict.UNKNOWN,
            fixture(List.of(current), 15728640L, List.of(), "OFFLINE", 0)
                .evaluate("r", true, List.of(), p -> fail())
                .verdict());
        assertEquals(Verdict.UNKNOWN, check(List.of(), Map.of()).verdict());
    }

    @Test
    void firmwareSpecificRulesOverrideInfoButPreserveConflicts() {
        info.put("install_dep_packages", "ignored");
        info.put("install_conflict_packages", "incompatible<3");
        List<Rule> rules = PackageRequirements.parse(info,
            "[runtime]\npkg_min_ver=3.10\npkg_max_ver=3.12\n[future]\nos_min_ver=7.3-12345",
            "7.2-65000");
        assertEquals(2, rules.size());
        assertEquals("runtime", rules.getFirst().id());
        assertFalse(rules.getFirst().matches("3.9"));
        assertTrue(rules.getFirst().matches("3.12"));
        assertFalse(rules.getFirst().matches("3.13"));
        assertTrue(rules.getLast().conflict());
        assertFalse(rules.getLast().matches("3.0"));
        assertThrows(IllegalArgumentException.class, () ->
            PackageRequirements.parse(info,
                "[runtime]\notherKey=5",
                "7.2-65000"));
    }

    @Test
    void versionsOutsideTheUpgradeWindowBlock() {
        for (String version : List.of("2.0-2", "2.1-3", "2.2-1")) {
            DevicePackageDto base = new DevicePackageDto(current.packageId(),
                current.name(),
                version,
                current.status(),
                current.ports());
            assertEquals(Verdict.BLOCKED,
                check(List.of(base), Map.of("state", "DIRECTORY")).verdict());
        }
    }
}

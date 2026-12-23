package com.morningtider.spk.artifact.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证机型白名单、架构族和固件区间同时生效。
 */
class DsmCompatibilityTest {

    @Test
    void checksModelAndFirmwareTogether() {
        DsmTarget device = DsmTarget.device("synology_r1000_923 ", "r1000");
        Map<String, String> info = Map.of("arch",
            "x86_64",
            "model",
            "synology_r1000_923+",
            "os_min_ver",
            "7.2.1-69057",
            "os_max_ver",
            "7.2.2-72806");
        assertTrue(DsmCompatibility.matches(info, "7.2-69057", device));
        assertFalse(DsmCompatibility.matches(info, "7.2.0-69057", device));
        assertFalse(DsmCompatibility.matches(info, "7.2-72807", device));
        assertFalse(DsmCompatibility.matches(info, "7.2-69057", DsmTarget.DEFAULT));
        assertFalse(DsmCompatibility.matches(info,
                "7.2-69057",
                DsmTarget.workflow("x86_64", null)));
        assertNull(DsmTarget.device("synology_r1000_923+", "geminilake"));
        assertNull(DsmTarget.device("synology_r1000_../log", "r1000"));
    }

    @Test
    void checksFamilyExclusionsAndNewPlatforms() {
        DsmTarget arm = DsmTarget.workflow("rtd1619b", "synology_rtd1619b_223");
        assertFalse(DsmCompatibility.matches(Map.of("arch",
                    "noarch",
                    "os_min_ver",
                    "7.0-40000",
                    "exclude_arch",
                    "armv8"),
                "",
                arm));
        assertFalse(DsmCompatibility.matches(Map.of("arch",
                    "aarch64",
                    "os_min_ver",
                    "7.0-40000",
                    "exclude_model",
                    "SYNOLOGY_RTD1619B_223"),
                "",
                arm));
        assertTrue(SpkArchitecture.accepts("armv8", "armada37xx"));
        assertTrue(SpkArchitecture.accepts("i686", "evansport"));
        assertTrue(SpkArchitecture.accepts("armv7", "alpine4k"));
        assertFalse(SpkArchitecture.accepts("x86_64", "newchip"));
        assertFalse(SpkArchitecture.overlaps("rtd1619b", "rtd1296"));
        assertTrue(SpkArchitecture.overlaps("armv8", "rtd1296"));
        assertTrue(DsmCompatibility.matches(Map.of("arch", "newchip", "os_min_ver", "7.0-40000"),
                "7.4-90080",
                DsmTarget.workflow("newchip", "synology_newchip_abc")));
    }
}

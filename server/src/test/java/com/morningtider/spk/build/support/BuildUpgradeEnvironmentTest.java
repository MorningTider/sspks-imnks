package com.morningtider.spk.build.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证工作台进程在精简环境下能够复用本机的 Docker 服务。
 */
class BuildUpgradeEnvironmentTest {

    @Test
    void configDirectoryComesOnlyFromTheTrustedSetting() {
        Map<String, String> environment = new HashMap<>(Map.of("SPK_ACCEPTANCE_CONFIG", "/untrusted"));
        BuildUpgradeEnvironment.configure(environment, null, null, "/trusted");
        assertEquals("/trusted", environment.get("SPK_ACCEPTANCE_CONFIG"));
        BuildUpgradeEnvironment.configure(environment, null, null, "");
        assertFalse(environment.containsKey("SPK_ACCEPTANCE_CONFIG"));
    }

    @Test
    void discoversDesktopForLaunchdWithoutOverridingExplicitConfiguration(@TempDir Path temp) throws Exception {
        Path system = temp.resolve("system.sock");
        Path desktop = Files.createFile(temp.resolve("desktop.sock"));
        Path bin = Files.createDirectory(temp.resolve("cli"));
        assertTrue(Files.createFile(bin.resolve("docker")).toFile().setExecutable(true));
        Map<String, String> env = new HashMap<>(Map.of("PATH", "/bin"));
        List<Path> candidates = List.of(temp, bin);
        BuildUpgradeEnvironment.configureDocker(env,
            system,
            desktop,
            candidates);
        assertEquals("unix://" + desktop, env.get("DOCKER_HOST"));
        env.put("DOCKER_HOST", "unix:///configured/socket");
        BuildUpgradeEnvironment.configureDocker(env,
            system,
            desktop,
            candidates);
        assertEquals("unix:///configured/socket", env.remove("DOCKER_HOST"));
        assertEquals("/bin:" + bin, env.get("PATH"));
        Files.createFile(system);
        BuildUpgradeEnvironment.configureDocker(env,
            system,
            desktop,
            candidates);
        assertFalse(env.containsKey("DOCKER_HOST"));
    }
}

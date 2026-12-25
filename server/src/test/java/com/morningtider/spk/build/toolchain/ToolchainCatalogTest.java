package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Query;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 目录协议使用内存响应，测试不访问公共服务。 */
class ToolchainCatalogTest {

    private static final String PLATFORM = "linux/amd64";
    private static final String DIGEST = "sha256:" + "a".repeat(64);
    private final ObjectMapper mapper = new ObjectMapper();
    private final ToolchainCatalog catalog = new ToolchainCatalog();
    private final BuildImageService registries = mock(BuildImageService.class);
    private int requests;

    private JsonNode tag(String name) {
        return mapper.valueToTree(Map.of("name",
                name,
                "images",
                List.of(Map.of("os",
                        "linux",
                        "architecture",
                        "amd64",
                        "digest",
                        DIGEST),
                    Map.of("os",
                        "linux",
                        "architecture",
                        "arm64",
                        "digest",
                        "sha256:" + "b".repeat(64)))));
    }

    @BeforeEach
    void setup() {
        PlatformSettingsService settings = mock(PlatformSettingsService.class);
        when(settings.automation()).thenReturn(AutomationSettings.defaults());
        when(registries.registries()).thenReturn(Set.of());
        ReflectionTestUtils.setField(catalog, "settings", settings);
        ReflectionTestUtils.setField(catalog, "registries", registries);
        ReflectionTestUtils.setField(catalog, "publicEnabled", true);
        ReflectionTestUtils.setField(catalog,
            "images",
            new TrustedToolImages() {
                @Override
                JsonNode read(String url) {
                    requests++;
                    if (url.equals("https://registry.npmjs.org/@pnpm%2fexe.linux-arm64/12.1.0")) {
                        return mapper.valueToTree(Map.of("name",
                                "@pnpm/exe.linux-arm64",
                                "version",
                                "12.1.0",
                                "dist",
                                Map.of("integrity",
                                    "sha512-" + "A".repeat(86) + "==")));
                    }
                    if (url.equals("https://registry.npmjs.org/pnpm")) {
                        return mapper.valueToTree(Map.of("versions",
                                Map.of("12.1.0",
                                    Map.of("optionalDependencies",
                                        Map.of("@pnpm/exe.linux-arm64",
                                            "12.1.0"),
                                        "dist",
                                        Map.of("integrity",
                                            "sha512-" + "B".repeat(86) + "==")),
                                    "10.4.0",
                                    Map.of("engines",
                                        Map.of("node", ">=18"),
                                        "dist",
                                        Map.of("integrity",
                                            "sha512-" + "A".repeat(86) + "==")))));
                    }
                    assertTrue(url.startsWith("https://hub.docker.com/v2/repositories/library/node/tags?"));
                    return mapper.valueToTree(Map.of("results",
                            List.of(tag("22.12.1"),
                                tag("22.14.0-bookworm"),
                                tag("23.1.0"),
                                tag("24.0.0-rc.1"))));
                }
            });
    }

    private BuildPipelineStageDto stage(Resolution pin, String lock) {
        return new BuildPipelineStageDto("app",
            pin.image(),
            ".",
            "",
            "dist",
            pin.template(),
            "app",
            List.of(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            pin.template(),
            lock);
    }

    private ToolRequirement node(String rule) {
        return new ToolRequirement("node", rule, "package.json");
    }

    @Test
    void reusesCompatibleLockAndMovesAcrossMajorVersions() {
        Resolution first = catalog.resolve(new Query("npm", PLATFORM, List.of(node(">=22 <23"))));
        assertEquals(PLATFORM + ";node=22.14.0", first.lock());
        BuildPipelineStageDto saved = stage(first, first.lock());
        assertEquals("LOCKED",
            catalog.recheck(saved, List.of(node(">=22"))).source());
        assertEquals(1, requests);
        assertEquals(PLATFORM + ";node=23.1.0",
            catalog.recheck(saved, List.of(node("23"))).lock());
        assertEquals(2, requests);
    }

    @Test
    void enforcesManagerDigestAndArchitecture() {
        Resolution result = catalog.resolve(new Query("pnpm",
                "linux/arm64",
                List.of(node("22"),
                    new ToolRequirement("pnpm", "10.4.0", "packageManager"))));
        assertEquals("docker.io/library/node@sha256:" + "b".repeat(64),
            result.image());
        assertEquals("linux/arm64;node=22.14.0;pnpm=10.4.0;sha512=" + "0".repeat(128),
            result.lock());
        assertTrue(ToolchainCatalog.validPin(stage(result, result.lock())));
        assertFalse(ToolchainCatalog.validPin(stage(result, result.lock().split(";sha512=")[0])));
        assertFalse(ToolchainCatalog.validPin(stage(result, result.lock() + ";node=20")));
    }

    @Test
    void resolvesChipNamesAndNativeManagerDigest() {
        Resolution result = catalog.resolve(new Query("pnpm",
                "rtd1619b",
                List.of(node("22"),
                    new ToolRequirement("pnpm", "12", "packageManager"))));
        assertEquals("linux/arm64;node=22.14.0;pnpm=12.1.0;native512=" + "0".repeat(128),
            result.lock());
        assertTrue(ToolchainCatalog.validPin(stage(result, result.lock())));
        assertEquals("linux/amd64",
            new Query("go", "geminilake", List.of()).platform());
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("go", "unknown", List.of())));
    }

    @Test
    void rejectsUnavailableConflictingAndForeignInputs() {
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("npm", PLATFORM, List.of(node("22"), node("23")))));
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("npm",
                    PLATFORM,
                    List.of(node("https://example.invalid")))));
        when(registries.registries()).thenReturn(Set.of("example.invalid"));
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("npm", PLATFORM, List.of(node("22")))));
        assertEquals(0, requests);
        when(registries.registries()).thenReturn(Set.of());
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("npm", PLATFORM, List.of(node("39")))));
        assertNull(TrustedToolImages.parse("npm", "linux/riscv64", tag("23.4.1")));
        assertNull(TrustedToolImages.parse("npm", PLATFORM, tag("23.4.1-beta")));
    }

    @Test
    void readsPinnedToolFamilies() {
        Map<String, String> names = Map.of("python",
            "3.12.7-slim-bookworm",
            "maven",
            "3.9.9-eclipse-temurin-21",
            "gradle",
            "8.14.3-jdk17",
            "go",
            "1.23.6-bookworm",
            "cargo",
            "1.84.0");
        names.forEach((tool, name) -> {
            Candidate parsed = TrustedToolImages.parse(tool,
                PLATFORM,
                tag(name));
            assertEquals(TrustedToolImages.repository(tool) + "@" + DIGEST,
                parsed.image());
            assertTrue(parsed.versions().containsKey(TrustedToolImages.tool(tool)));
        });
        assertEquals("21",
            TrustedToolImages.parse("maven", PLATFORM, tag(names.get("maven")))
                .versions()
                .get("jdk"));
    }
}

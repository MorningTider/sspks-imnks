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
import com.morningtider.spk.build.mapper.ToolchainCacheMapper;
import com.morningtider.spk.build.service.BuildImageService;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Query;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Access;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.OperationFixtures;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import java.net.Proxy;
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
    private final PlatformSettingsService settings = OperationFixtures.settings(1024L * 1024);
    private final ToolchainCatalog catalog = new ToolchainCatalog();
    private final BuildImageService registries = mock(BuildImageService.class);
    private int requests;

    @Test
    void managedPrefixPinsNeedCompleteCoverageAcrossAlternatives() {
        String template = "custom:compiler:long";
        for (String allowed : List.of("*",
            "21",
            "21.x",
            ">=21 <21.1 || >=21.1 <22",
            "[21,22)")) {
            assertTrue(ToolVersions.matchesLock(template, "21", allowed),
                allowed);
        }
        for (String narrow : List.of("=21.0.0",
            "!=21.2",
            ">=21 <21.1 || >=21.2 <22")) {
            assertFalse(ToolVersions.matchesLock(template, "21", narrow),
                narrow);
        }
        assertFalse(ToolVersions.matchesLock(template, "21.0", ">=21.0 <21.0.1"));
        assertFalse(ToolVersions.matchesLock(template, "21.0", "!=21.0.2"));
        assertTrue(ToolVersions.matchesLock(template,
                "21.0",
                ">=21.0 <21.0.1 || >=21.0.1 <21.1"));
        assertTrue(ToolVersions.matchesLock(template, "21.0.0", ">=21.0 <21.0.1"));
        assertTrue(ToolVersions.matchesLock("maven", "21", ">=21 <21.1"));
        assertTrue(ToolVersions.matchesLock(template, "21.0.5", ">=21 <21.1"));
        assertFalse(ToolVersions.matchesLock(template, "21.2", ">=21 <21.1"));
    }

    @Test
    void platformMetadataPreservesProtocolAndStopsOnUntrustedResponses() {
        List<String> calls = new java.util.ArrayList<>();
        for (int status : List.of(503, 401, 302)) {
            calls.clear();
            TrustedToolImages client = new TrustedToolImages() {
                @Override
                JsonNode download(String endpoint,
                    Proxy connection,
                    String origin) {
                    assertEquals("registry.npmjs.org", origin);
                    calls.add(endpoint);
                    if (calls.size() == 1) throw rejected(status);
                    return mapper.createObjectNode();
                }
            };
            Access access = new Access("hub.docker.com",
                "direct",
                Proxy.NO_PROXY,
                0,
                List.of(new Endpoint("registry.npmjs.org",
                        "https://mirror.example/root",
                        "direct",
                        Proxy.NO_PROXY),
                    new Endpoint("registry.npmjs.org",
                        "https://registry.npmjs.org",
                        "direct",
                        Proxy.NO_PROXY)));
            String source = ToolMetadata.NPM.url("/@pnpm%2fexe.linux-arm64/1.0.0");
            if (status == 503) client.withAccess(access, () ->
                client.read(source));
            else assertThrows(BuildException.class, () ->
                client.withAccess(access, () -> client.read(source)));
            assertEquals("https://mirror.example/root/@pnpm%2fexe.linux-arm64/1.0.0",
                calls.getFirst());
            assertEquals(status == 503 ? 2 : 1, calls.size());
        }
    }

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
        when(registries.registries()).thenReturn(Set.of());
        ReflectionTestUtils.setField(catalog, "settings", settings);
        ReflectionTestUtils.setField(catalog, "registries", registries);
        TrustedToolImages images = new TrustedToolImages() {
            @Override
            Access access(String template) {
                return new Access(registry(template), "direct", Proxy.NO_PROXY);
            }

            @Override
            JsonNode read(String url) {
                requests++;
                if (url.startsWith("https://hub.docker.com/v2/namespaces/library/repositories/php/tags?")) {
                    return mapper.valueToTree(Map.of("results",
                            List.of(tag("8.3.7-cli-bookworm"),
                                tag("9.0.0-fpm"),
                                tag("8.4.1-cli-alpine"))));
                }
                if (url.startsWith("https://hub.docker.com/v2/namespaces/library/repositories/gcc/tags?")) {
                    return mapper.valueToTree(Map.of("results",
                            List.of(tag("14.4.0"), tag("15.2.0-trixie"))));
                }
                if (url.equals("https://repo.packagist.org/p2/composer/composer.json")) {
                    return mapper.valueToTree(Map.of("minified",
                            "composer/2.0",
                            "packages",
                            Map.of("composer/composer",
                                List.of(Map.of("version",
                                        "2.13.0",
                                        "require",
                                        Map.of("php", "^9.1")),
                                    Map.of("version",
                                        "2.12.0-beta",
                                        "require",
                                        Map.of("php", "^8.0")),
                                    Map.of("version", "2.11.1")))));
                }
                if (url.equals("https://getcomposer.org/download/2.11.1/composer.phar.sha256sum")) {
                    return mapper.valueToTree(Map.of("sha256", "c".repeat(64)));
                }
                if (url.equals("https://mcr.microsoft.com/v2/dotnet/sdk/tags/list")) {
                    return mapper.valueToTree(Map.of("name",
                            "dotnet/sdk",
                            "tags",
                            List.of("9.0.100",
                                "9.0.201",
                                "9.0.202-preview",
                                "10.0.201")));
                }
                if (url.equals("https://mcr.microsoft.com/v2/dotnet/sdk/manifests/9.0.201")) {
                    return mapper.valueToTree(Map.of("schemaVersion",
                            2,
                            "manifests",
                            List.of(Map.of("platform",
                                    Map.of("os",
                                        "windows",
                                        "architecture",
                                        "amd64"),
                                    "digest",
                                    "sha256:" + "c".repeat(64)),
                                Map.of("platform",
                                    Map.of("os",
                                        "linux",
                                        "architecture",
                                        "amd64"),
                                    "digest",
                                    DIGEST))));
                }
                if (url.equals("https://pypi.org/pypi/cmake/json")) {
                    return mapper.valueToTree(Map.of("releases",
                            Map.of("3.30.5",
                                List.of(Map.of("filename",
                                        "cmake-3.30.5-py3-none-manylinux2014_x86_64.manylinux_2_17_x86_64.whl",
                                        "digests",
                                        Map.of("sha256", "d".repeat(64))),
                                    Map.of("filename",
                                        "cmake-3.30.5-py3-none-manylinux2014_aarch64.whl",
                                        "digests",
                                        Map.of("sha256", "e".repeat(64)))))));
                }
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
                                    Map.of("@pnpm/exe.linux-arm64", "12.1.0"),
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
                assertTrue(url.startsWith("https://hub.docker.com/v2/namespaces/library/repositories/node/tags?"));
                return mapper.valueToTree(Map.of("results",
                        List.of(tag("22.12.1"),
                            tag("22.14.0-bookworm"),
                            tag("23.1.0"),
                            tag("24.0.0-rc.1"))));
            }
        };
        ReflectionTestUtils.setField(catalog, "images", images);
        ToolchainCache cache = new ToolchainCache();
        ReflectionTestUtils.setField(cache, "images", images);
        ReflectionTestUtils.setField(cache, "json", mapper);
        ReflectionTestUtils.setField(cache, "settings", settings);
        ReflectionTestUtils.setField(cache,
            "records",
            mock(ToolchainCacheMapper.class));
        ReflectionTestUtils.setField(catalog, "cache", cache);
    }

    private BuildPipelineStageDto stage(Resolution pin, String lock) {
        return new BuildPipelineStageDto("app",
            pin.image(),
            ".",
            "",
            "dist",
            Set.of("dotnet", "composer", "cmake").contains(pin.template())
                ? "shell"
                : pin.template(),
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
    void dotnetUsesItsOwnRegistryAndLinuxDigest() {
        Query query = new Query("dotnet",
            PLATFORM,
            List.of(new ToolRequirement("dotnet", "9.0", "global.json")));
        when(registries.registries()).thenReturn(Set.of("docker.io"));
        assertThrows(BuildException.class, () -> catalog.resolve(query));
        assertEquals(0, requests);
        when(registries.registries()).thenReturn(Set.of("mcr.microsoft.com"));
        Resolution sdk = catalog.resolve(query);
        assertEquals("mcr.microsoft.com/dotnet/sdk@" + DIGEST, sdk.image());
        assertEquals(PLATFORM + ";dotnet=9.0.201", sdk.lock());
        BuildPipelineStageDto saved = stage(sdk, sdk.lock());
        assertTrue(ToolchainCatalog.validPin(saved));
        assertEquals("LOCKED", catalog.recheck(saved, query.tools()).source());
        assertThrows(BuildException.class, () ->
            catalog.requirePublic("composer"));
        when(registries.registries()).thenReturn(Set.of("docker.io"));
        assertThrows(BuildException.class, () ->
            catalog.recheck(saved, query.tools()));
        assertThrows(BuildException.class, () ->
            catalog.requirePublic("dotnet"));
        assertEquals(2, requests);
    }

    @Test
    void pinsBothCompilerAndAdditionalToolAndRefusesIncompleteLocks() {
        Resolution composer = catalog.resolve(new Query("composer",
                PLATFORM,
                List.of(new ToolRequirement("php", "^8", "composer.json"))));
        assertEquals("docker.io/library/php@" + DIGEST, composer.image());
        assertEquals(PLATFORM + ";composer=2.11.1;php=8.3.7;sha256=" + "c".repeat(64),
            composer.lock());
        Resolution cmake = catalog.resolve(new Query("cmake",
                "linux/arm64",
                List.of(new ToolRequirement("gcc", "14", ".tool-versions"),
                    new ToolRequirement("cmake", ">=3.14", "CMakeLists.txt"))));
        assertEquals("linux/arm64;cmake=3.30.5;gcc=14.4.0;sha256=" + "e".repeat(64),
            cmake.lock());
        Resolution renewed = catalog.recheck(stage(cmake, cmake.lock()),
            List.of(new ToolRequirement("gcc", "15", ".tool-versions")));
        assertEquals("15.2.0", renewed.versions().get("gcc"));
        for (Resolution pin : List.of(cmake, composer)) {
            assertTrue(ToolchainCatalog.validPin(stage(pin, pin.lock())));
            assertFalse(ToolchainCatalog.validPin(stage(pin, pin.lock().split(";sha256=")[0])));
            assertFalse(ToolchainCatalog.validPin(stage(pin, pin.lock().replaceFirst(";[a-z]+=[^;]+", ""))));
            assertFalse(ToolchainCatalog.validPin(stage(pin, pin.lock() + ";sha256=1")));
        }
        assertThrows(BuildException.class, () ->
            catalog.resolve(new Query("cmake",
                    PLATFORM,
                    List.of(new ToolRequirement("clang", "17", "compiler")))));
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

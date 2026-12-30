package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.entity.ToolchainMirrorDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Access;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.component.DeploymentProxies;
import com.morningtider.spk.platform.component.NetworkRoutes;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 使用本地 OCI 响应核对多版本目录、读取边界和架构隔离。 */
class RegistryDirectoryTest {

    private static final String HOST = "registry.example.org";
    private static final Access ACCESS = new Access(HOST,
        "direct",
        Proxy.NO_PROXY,
        3);
    private static final String SHA = "sha256:" + "a".repeat(64);
    private static final String AMD = "linux/amd64";
    private static final List<ToolRequirement> RULES = List.of(new ToolRequirement("python", ">=3.12,<3.14", ""));
    private final Map<String, Integer> reads = new HashMap<>();
    private final Map<String, byte[]> data = new HashMap<>();
    private final ObjectMapper json = new ObjectMapper();
    private long revision = 3;
    private Proxy expectedProxy = Proxy.NO_PROXY;
    private int denied;
    private int challenges;
    private int alternateReads;

    private MirrorCatalog source(List<String> names,
        String digest) throws Exception {
        byte[] index = json.writeValueAsBytes(Map.of("schemaVersion",
                2,
                "manifests",
                List.of(Map.of("digest",
                        digest,
                        "platform",
                        Map.of("os", "linux", "architecture", "amd64")))));
        for (String name : names) data.put("manifests/" + name, index);
        data.put("tags/list",
            json.writeValueAsBytes(Map.of("name", "library/python", "tags", names)));
        RegistryIndex registry = new RegistryIndex() {
            @Override
            Reply fetch(String url,
                String token,
                Transport transport,
                boolean sample) {
                assertFalse(sample);
                assertEquals(expectedProxy, transport.proxy());
                assertEquals(revision > 0, transport.managed());
                assertTrue(transport.timeout(30000) > 0);
                if (url.equals("https://" +
                            HOST +
                            "/token?service=" +
                            HOST +
                            "&scope=repository:library/python:pull")) {
                    assertEquals(null, token);
                    challenges++;
                    return new Reply(200,
                        null,
                        null,
                        "{\"token\":\"anonymous\"}".getBytes());
                }
                if (url.startsWith("https://backup.example/v2/library/python/")) {
                    assertNull(token);
                    alternateReads++;
                    String key = url.substring(url.lastIndexOf("/manifests/") + 1);
                    return new Reply(200, null, null, data.get(key));
                }
                String base = "https://" + HOST + "/v2/library/python/";
                assertTrue(url.startsWith(base));
                String key = url.substring(base.length());
                if (key.startsWith("manifests/")) {
                    if (denied != 0) return new Reply(denied, null, null, null);
                    if (token == null) return new Reply(401,
                        "Bearer realm=\"https://" +
                            HOST +
                            "/token\",service=\"" +
                            HOST +
                            "\"",
                        null,
                        null);
                    assertEquals("anonymous", token);
                }
                if (key.equals("manifests/3.13.2-trixie")) return new Reply(404,
                    null,
                    null,
                    null);
                assertTrue(data.containsKey(key), key);
                reads.merge(key, 1, Integer::sum);
                return new Reply(200, null, null, data.get(key));
            }
        };
        ReflectionTestUtils.setField(registry, "mapper", json);
        MirrorCatalog mirrors = new MirrorCatalog() {
            @Override
            public Endpoint current() {
                return new Endpoint(HOST, null, revision);
            }
        };
        ReflectionTestUtils.setField(mirrors, "registry", registry);
        return mirrors;
    }

    @Test
    void retainsLatestMatchingPatchesAndVariantsWithoutMixingArchitectures() throws Exception {
        MirrorCatalog source = source(List.of("latest",
                "3.13.2-trixie",
                "3.14.0",
                "3.13.1",
                "3.13.2",
                "3.13.1-slim",
                "3.13.2-slim",
                "3.13.4-rc",
                "3.12.5-slim-bookworm",
                "3.12.4",
                "3.11.5",
                "../other"),
            SHA);
        List<Candidate> rows = RegistryIndex.withDirectory(() -> {
            List<Candidate> matches = source.directory(ACCESS,
                "python",
                AMD,
                RULES);
            assertTrue(source
                    .directory(ACCESS, "python", "linux/arm64", RULES)
                    .isEmpty());
            return matches;
        });
        assertEquals(List.of("3.13.2", "3.13.2-slim", "3.12.5-slim-bookworm", "3.12.4"),
            rows.stream().map(Candidate::tag).toList());
        assertTrue(rows
                .stream()
                .allMatch(row ->
                    row.image().startsWith("docker.io/library/python@sha256:")));
        assertEquals(5, reads.size());
        assertTrue(reads
                .values()
                .stream()
                .allMatch(count -> count == 1));
        RegistryIndex.withDirectory(() ->
            source.directory(ACCESS, "python", AMD, RULES));
        assertEquals(2, reads.get("tags/list"));
    }

    @Test
    void refusesInvalidDataAndStaleRoute() throws Exception {
        MirrorCatalog source = source(List.of("3.13.0"), "forged");
        assertEquals(BuildErrorCode.TOOLCHAIN_DATA.getCode(),
            assertThrows(BuildException.class, () ->
                source.directory(ACCESS, "python", AMD, RULES)).getErrorCode());
        reads.clear();
        assertThrows(BuildException.class, () ->
            source.directory(ACCESS, "python", "linux/riscv64", RULES));
        revision++;
        assertEquals(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED.getCode(),
            assertThrows(BuildException.class, () ->
                source.directory(ACCESS, "python", AMD, RULES)).getErrorCode());
        assertTrue(reads.isEmpty());
    }

    @Test
    void capsQueriesAndReservesRoomForMultipleMinorReleases() throws Exception {
        List<String> names = IntStream.range(0, 30)
            .boxed()
            .flatMap(minor ->
                List.of("",
                    "-slim",
                    "-bookworm",
                    "-trixie",
                    "-slim-bookworm",
                    "-slim-trixie")
                    .stream()
                    .map(suffix -> "3." + minor + ".1" + suffix))
            .toList();
        List<Candidate> rows = source(names, SHA).directory(ACCESS,
            "python",
            AMD,
            List.of());
        assertEquals(24, rows.size());
        assertTrue(rows
                .stream()
                .anyMatch(row -> row.tag().equals("3.26.1-slim-bookworm")));
        assertTrue(rows
                .stream()
                .anyMatch(row -> row.tag().equals("3.29.1-slim-bookworm")));
    }

    @Test
    void selectedDeployedMirrorUsesConfiguredProxyAndNeverFallsBackAfterDenial() throws Exception {
        revision = 0;
        expectedProxy = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("proxy.example.org", 8080));
        MirrorCatalog fixture = source(List.of("3.15.3",
                "3.14.11",
                "3.13.18",
                "3.13.18-slim-bookworm",
                "3.12.16"),
            SHA);
        MirrorCatalog catalog = new MirrorCatalog();
        ToolchainOriginMapper origins = mock(ToolchainOriginMapper.class);
        DeploymentProxies approved = mock(DeploymentProxies.class);
        NetworkRoutes routes = mock(NetworkRoutes.class);
        when(approved.mirror("registry")).thenReturn(HOST);
        when(origins.selected()).thenReturn("registry");
        when(routes.toolchainRoute()).thenReturn("proxy:registered");
        when(routes.toolchain(Proxy.NO_PROXY)).thenReturn(expectedProxy);
        ReflectionTestUtils.setField(catalog, "approved", approved);
        ReflectionTestUtils.setField(catalog, "mapper", origins);
        ReflectionTestUtils.setField(catalog,
            "registry",
            ReflectionTestUtils.getField(fixture, "registry"));
        TrustedToolImages images = new TrustedToolImages();
        ReflectionTestUtils.setField(images, "mirrors", catalog);
        ReflectionTestUtils.setField(images, "routes", routes);
        Access access = images.access("python");
        assertEquals(new Access(HOST, "proxy:registered", expectedProxy),
            access);
        images.withAccess(access, () -> {
            List<Candidate> rows = images.releases("python", AMD, RULES, true);
            assertEquals(List.of("3.13.18", "3.13.18-slim-bookworm", "3.12.16"),
                rows.stream().map(Candidate::tag).toList());
            assertTrue(images.releases("python", "linux/arm64", RULES, true).isEmpty());
            return null;
        });
        assertEquals(1, challenges);
        assertEquals(1, reads.get("tags/list"));
        denied = 403;
        assertEquals(BuildErrorCode.TOOLCHAIN_AUTH.getCode(),
            assertThrows(BuildException.class, () ->
                images.withAccess(access, () ->
                    images.releases("python", AMD, RULES, true))).getErrorCode());
        when(origins.selected()).thenReturn("@managed:registry");
        when(origins.entry("registry")).thenReturn(new ToolchainMirrorDo("registry", HOST, null, 4));
        assertEquals(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT.getCode(),
            assertThrows(BuildException.class, () ->
                images.access("python")).getErrorCode());
        assertThrows(BuildException.class, () ->
            images.withAccess(access, () ->
                images.releases("python", AMD, RULES, true)));
        assertEquals(2, reads.get("tags/list"));
    }

    @Test
    void continuesDirectoryAtFailedManifestAndScopesCacheToBothSites() throws Exception {
        revision = 0;
        MirrorCatalog fixture = source(List.of("3.13.2", "3.12.1"), SHA);
        RegistryIndex index = (RegistryIndex) ReflectionTestUtils.getField(fixture,
            "registry");
        MirrorCatalog.Endpoint pair = new MirrorCatalog.Endpoint(HOST,
            null,
            0,
            List.of(new MirrorCatalog.Endpoint("backup.example", null, 0)));
        denied = 503;
        assertEquals(2,
            index.directory(pair, "python", AMD, RULES, expectedProxy).size());
        assertEquals(2, alternateReads);
        assertEquals(1, reads.get("tags/list"));
        denied = 403;
        assertThrows(BuildException.class, () ->
            index.directory(pair, "python", AMD, RULES, expectedProxy));
        assertEquals(2, alternateReads);
        Access primary = new Access(HOST, "direct", expectedProxy);
        Access multi = new Access(HOST,
            "direct",
            expectedProxy,
            0,
            List.of(),
            pair.fallbacks());
        assertFalse(ToolchainCache.scope(primary).equals(ToolchainCache.scope(multi)));
    }
}

package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.ImageMirrorRoutes;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.MirrorCatalog.Endpoint;
import com.morningtider.spk.platform.component.DeploymentProxies;
import java.net.Proxy;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 用独立的 OCI 响应验证手动预热的标签解析、固定摘要与跨站授权边界。
 */
class ImageTagResolverTest {

    private static final String PRIMARY = "first.example.org";
    private static final String SECOND = "second.example.org";
    private static final String TARGET = "linux/amd64";
    private static final List<Endpoint> SITES = List.of(new Endpoint(PRIMARY, null, 0),
        new Endpoint(SECOND, null, 0));
    private static final Set<String> ALLOWED = Set.of(PRIMARY, "docker.io");
    private final ImageMirrorRoutes routes = mock(ImageMirrorRoutes.class);
    private final TrustedToolImages images = mock(TrustedToolImages.class);
    private final MirrorCatalog mirrors = mock(MirrorCatalog.class);
    private final ImageTagResolver resolver = new ImageTagResolver();

    private void wire(RegistryIndex registry) {
        ReflectionTestUtils.setField(resolver, "routes", routes);
        ReflectionTestUtils.setField(resolver, "images", images);
        ReflectionTestUtils.setField(resolver, "mirrors", mirrors);
        ReflectionTestUtils.setField(resolver, "registry", registry);
        when(images.routeForOrigin(PRIMARY)).thenReturn(new TrustedToolImages.Access(PRIMARY, "direct", Proxy.NO_PROXY));
    }

    @Test
    void rejectsImplicitTagsAndUnapprovedNamesBeforeAnyNetworkCall() {
        RegistryIndex registry = mock(RegistryIndex.class);
        wire(registry);
        for (String image : List.of("node",
            "node:",
            "registry.example.org/tool:1",
            "https://first.example.org/a:1",
            "a/../b:v1",
            "foo//bar:0",
            "a:tag?k=1",
            "admin@first.example.org/app:0",
            "docker.io/:0",
            "sha256:abc",
            "node:tag@sha256:" + "d".repeat(64),
            "node:" + "e".repeat(129))) {
            BuildException failure = assertThrows(BuildException.class, () ->
                resolver.resolve(image, TARGET, ALLOWED));
            assertEquals(BuildErrorCode.BUILD_IMAGE_REFERENCE_FORBIDDEN.getCode(),
                failure.getErrorCode());
        }
        verifyNoInteractions(registry, routes, images, mirrors);
    }

    @Test
    void preservesCanonicalRepositoryAndDetectsPolicyChangeBeforeQueueing() {
        RegistryIndex registry = mock(RegistryIndex.class);
        wire(registry);
        String digest = "sha256:" + "a".repeat(64);
        for (String[] row : List.of(new String[] { "alpine:3", "docker.io", "library/alpine" },
            new String[] {
                "docker.io/alpine:3",
                "docker.io",
                "library/alpine",
            },
            new String[] { "team/service:3", "docker.io", "team/service" },
            new String[] { PRIMARY + "/team/a/b:3", PRIMARY, "team/a/b" })) {
            when(routes.hosts(row[1], row[2])).thenReturn(List.of(PRIMARY, SECOND));
            when(registry.pinTag(SITES, row[2], "3", TARGET, Proxy.NO_PROXY)).thenReturn(digest);
            assertEquals(row[1] + "/" + row[2] + "@" + digest,
                resolver.resolve(row[0], TARGET, ALLOWED));
        }
        when(routes.hosts("docker.io", "team/service"))
            .thenReturn(List.of(PRIMARY, SECOND))
            .thenReturn(List.of(SECOND));
        BuildException changed = assertThrows(BuildException.class, () ->
            resolver.resolve("team/service:3", TARGET, ALLOWED));
        assertEquals(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED.getCode(),
            changed.getErrorCode());
    }

    private static String digest(byte[] body) throws Exception {
        return ("sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
    }

    private final List<String> reads = new ArrayList<>();
    private String expected;

    private RegistryIndex source(String fault) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        byte[] meta = mapper.writeValueAsBytes(Map.of("os", "linux", "architecture", "amd64"));
        String config = digest(meta);
        byte[] manifest = mapper.writeValueAsBytes(Map.of("schemaVersion",
                2,
                "config",
                Map.of("digest", config),
                "layers",
                List.of(Map.of("digest", "sha256:" + "e".repeat(64)))));
        expected = digest(manifest);
        Map<String, String> platform = Map.of("os",
            "linux",
            "architecture",
            "amd64");
        Map<String, Object> selected = Map.of("platform",
            platform,
            "digest",
            expected);
        byte[] list = mapper.writeValueAsBytes(Map.of("schemaVersion",
                2,
                "manifests",
                List.of(Map.of("platform",
                        platform,
                        "digest",
                        fault.equals("ambiguous") ? config : expected),
                    selected)));
        String base = "/v2/team/tool/";
        RegistryIndex registry = new RegistryIndex() {
            @Override
            Reply fetch(String url,
                String token,
                Transport transport,
                boolean sample) {
                reads.add(url);
                if (url.startsWith("https://middle.example.org/")) {
                    assertNull(token);
                    return new Reply(503, null, null, null);
                }
                assertTrue(transport.deadline() > 0);
                assertFalse(sample);
                boolean backup = url.startsWith("https://" + SECOND + "/");
                if (url.equals("https://auth.example.org/issue?service=" +
                            SECOND +
                            "&scope=repository:team/tool:pull")) {
                    assertNull(token);
                    return new Reply(200,
                        null,
                        null,
                        "{\"token\":\"test,second\"}".getBytes());
                }
                if (backup && token == null) return new Reply(401,
                    "Bearer realm=\"https://auth.example.org/issue\"",
                    null,
                    null);
                if (backup) assertEquals("test,second", token);
                if (url.endsWith(base + "manifests/v1")) {
                    if (fault.equals("missing")) return new Reply(404,
                        null,
                        null,
                        null);
                    if (fault.equals("auth")) return new Reply(403,
                        null,
                        null,
                        null);
                    if (fault.equals("tls")) throw new BuildException(BuildErrorCode.TOOLCHAIN_TLS);
                    if (fault.equals("rate") && !backup) return new Reply(429,
                        null,
                        null,
                        null);
                    return new Reply(200,
                        null,
                        null,
                        fault.equals("single") ? manifest : list);
                }
                if (url.endsWith(base + "manifests/" + expected)) {
                    if (!backup && fault.equals("busy")) return new Reply(503,
                        null,
                        null,
                        null);
                    return new Reply(200,
                        null,
                        null,
                        fault.equals("child") ? meta : manifest);
                }
                assertTrue(url.endsWith(base + "blobs/" + config));
                return new Reply(200,
                    null,
                    null,
                    fault.equals("config") ? manifest : meta);
            }
        };
        DeploymentProxies proxies = mock(DeploymentProxies.class);
        when(proxies.mirrors()).thenReturn(Map.of("secondary", SECOND));
        ReflectionTestUtils.setField(registry, "mapper", mapper);
        ReflectionTestUtils.setField(registry, "approved", proxies);
        when(proxies.authHost(SECOND)).thenReturn("auth.example.org");
        return registry;
    }

    @Test
    void resolvesSingleAndMultiPlatformAndResumesByDigestOnTransientFailure() throws Exception {
        for (String fault : List.of("single", "none", "busy", "rate")) {
            reads.clear();
            RegistryIndex registry = source(fault);
            assertEquals(expected,
                registry.pinTag(SITES,
                    "team/tool",
                    "v1",
                    TARGET,
                    Proxy.NO_PROXY));
            assertEquals(fault.equals("busy") || fault.equals("rate"),
                reads
                    .stream()
                    .anyMatch(url -> url.startsWith("https://" + SECOND)));
            if (fault.equals("busy")) assertEquals(1L,
                reads
                    .stream()
                    .filter(url -> url.endsWith("manifests/v1"))
                    .count());
        }
    }

    @Test
    void visitsBackupsInOrderAndObtainsANewSessionAtTheLastSite() throws Exception {
        RegistryIndex registry = source("rate");
        List<Endpoint> order = List.of(SITES.getFirst(),
            new Endpoint("middle.example.org", null, 0),
            SITES.getLast());
        assertEquals(expected,
            registry.pinTag(order, "team/tool", "v1", TARGET, Proxy.NO_PROXY));
        assertEquals(List.of(PRIMARY, "middle.example.org", SECOND),
            reads
                .stream()
                .filter(url -> url.endsWith("manifests/v1"))
                .map(url -> java.net.URI.create(url).getHost())
                .distinct()
                .toList());
        assertEquals(1L,
            reads
                .stream()
                .filter(url -> url.startsWith("https://auth.example.org/"))
                .count());
    }

    @Test
    void neverRetriesIntegrityAuthenticationOrPlatformFailuresAtAnotherSite() throws Exception {
        for (String fault : List.of("auth",
            "missing",
            "tls",
            "ambiguous",
            "child",
            "config",
            "architecture")) {
            reads.clear();
            RegistryIndex registry = source(fault);
            String platform = fault.equals("architecture")
                ? "linux/arm64"
                : TARGET;
            BuildException failure = assertThrows(BuildException.class, () ->
                registry.pinTag(SITES,
                    "team/tool",
                    "v1",
                    platform,
                    Proxy.NO_PROXY));
            BuildErrorCode code = switch (fault) {
                case "missing" -> BuildErrorCode.BUILD_IMAGE_TAG_MISSING;
                case "tls" -> BuildErrorCode.TOOLCHAIN_TLS;
                case "auth" -> BuildErrorCode.TOOLCHAIN_AUTH;
                case "architecture" -> BuildErrorCode.BUILD_IMAGE_PLATFORM_MISSING;
                default -> BuildErrorCode.BUILD_IMAGE_MANIFEST_INVALID;
            };
            assertEquals(code.getCode(), failure.getErrorCode());
            assertTrue(reads
                    .stream()
                    .allMatch(url -> url.startsWith("https://" + PRIMARY)));
        }
    }
}

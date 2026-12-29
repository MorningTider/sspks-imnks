package com.morningtider.spk.build.toolchain;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.ToolchainOriginMapper;
import com.morningtider.spk.platform.component.DeploymentProxies;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** 伪造不同协议响应，不需要访问镜像站。 */
class RegistryIndexTest {

    private final ObjectMapper json = new ObjectMapper();
    private static final String HOST = "registry.example.org";
    private static final String CDN = "cdn.example.org";
    private static final String TARGET = "linux/amd64";

    private static String sha(byte[] bytes) throws Exception {
        return ("sha256:" +
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    private RegistryIndex source(String repo,
        String tag,
        String fault) throws Exception {
        String base = "https://" + HOST + "/v2/library/" + repo + "/";
        byte[] meta = json.writeValueAsBytes(Map.of("os",
                "linux",
                "architecture",
                "os".equals(fault) ? "arm64" : "amd64"));
        byte[] layer = "data".getBytes();
        String layerBlob = base + "blobs/" + sha(layer);
        byte[] child = json.writeValueAsBytes(Map.of("schemaVersion",
                2,
                "layers",
                List.of(Map.of("digest", sha(layer), "size", layer.length)),
                "config",
                Map.of("digest", sha(meta))));
        byte[] list = json.writeValueAsBytes(Map.of("schemaVersion",
                2,
                "manifests",
                List.of(Map.of("digest",
                        sha(child),
                        "platform",
                        Map.of("os", "linux", "architecture", "amd64")))));
        byte[] tags = json.writeValueAsBytes(Map.of("name",
                "library/" + repo,
                "tags",
                List.of("latest", "4.3.0-beta", tag)));
        String config = base + "blobs/" + sha(meta);
        String manifest = base + "manifests/" + sha(child);
        RegistryIndex index = new RegistryIndex() {
            @Override
            Reply fetch(String url,
                String token,
                Transport transport,
                boolean sample) {
                assertEquals("managed".equals(fault), transport.managed());
                assertSame(Proxy.NO_PROXY, transport.proxy());
                if (url.equals(layerBlob)) return new Reply(200,
                    null,
                    null,
                    "layer".equals(fault) ? meta : layer);
                if (url.equals(base + "tags/list")) return new Reply(200,
                    null,
                    null,
                    tags);
                if (url.equals("https://" +
                            HOST +
                            "/auth?service=" +
                            HOST +
                            "&scope=repository:library/" +
                            repo +
                            ":pull")) {
                    assertNull(token);
                    return new Reply(200,
                        null,
                        null,
                        "{\"token\":\"valid\"}".getBytes());
                }
                if (url.equals(base + "manifests/" + tag)) {
                    if (token == null) return new Reply(401,
                        "Bearer realm=\"https://" +
                            ("realm".equals(fault) ? CDN : HOST) +
                            "/auth\"",
                        null,
                        null);
                    return new Reply(200, null, null, list);
                }
                if (url.equals(manifest)) return new Reply(200,
                    null,
                    null,
                    "digest".equals(fault) ? meta : child);
                if (url.equals(config)) return new Reply(307,
                    null,
                    "https://" +
                        ("redirect".equals(fault) ? "other.example.org" : CDN) +
                        "/blob",
                    null);
                assertEquals("https://" + CDN + "/blob", url);
                assertNull(token);
                return new Reply(200,
                    null,
                    null,
                    "download".equals(fault) ? child : meta);
            }
        };
        ReflectionTestUtils.setField(index, "mapper", json);
        return index;
    }

    @Test
    void managedSiteKeepsPublicTransportForTokenManifestConfigLayerAndCdn() throws Exception {
        RegistryIndex.Result result = source("golang",
            "1.22.8",
            "managed").checkPublic(HOST, CDN, "go", TARGET, List.of(), Proxy.NO_PROXY, true);
        assertTrue(result.download());
        assertEquals("1.22.8", result.candidate().tag());
    }

    @Test
    void managedSitesRefuseProxyAndPrivateAddressesBeforeReadingTags() {
        RegistryIndex index = new RegistryIndex();
        Proxy proxy = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("gateway.example", 8080));
        BuildException denied = assertThrows(BuildException.class, () ->
            index.checkPublic(HOST, CDN, "npm", TARGET, List.of(), proxy, false));
        assertEquals(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT.getCode(),
            denied.getErrorCode());
        RegistryIndex.Result result = index.checkPublic("localhost",
            CDN,
            "npm",
            TARGET,
            List.of(),
            Proxy.NO_PROXY,
            true);
        assertFalse(result.tags());
        assertEquals(new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_ADDRESS).getMessage(),
            result.failure());
    }

    @Test
    void checksBothDescriptorsAndDoesNotForwardBearer() throws Exception {
        for (String name : List.of("golang", "node")) {
            String template = name.equals("golang") ? "go" : "npm";
            RegistryIndex.Result r = source(name, "1.22.8", "").check(HOST,
                CDN,
                template,
                TARGET,
                List.of(),
                Proxy.NO_PROXY,
                false);
            assertTrue(r.download());
            assertTrue(r
                    .candidate()
                    .image()
                    .startsWith("docker.io/library/" + name + "@sha256:"));
            assertEquals("1.22.8", r.candidate().tag());
        }
    }

    @Test
    void rejectsUntrustedOriginsAndForgedContent() throws Exception {
        for (String fault : Set.of("realm",
            "redirect",
            "digest",
            "download",
            "os")) {
            RegistryIndex index = source("golang", "1.22.8", fault);
            RegistryIndex.Result check = index.check(HOST,
                CDN,
                "go",
                TARGET,
                List.of(),
                Proxy.NO_PROXY,
                true);
            assertFalse(check.download());
            assertNotNull(check.failure());
            assertThrows(BuildException.class, () ->
                index.check(HOST,
                    CDN,
                    "go",
                    TARGET,
                    List.of(),
                    Proxy.NO_PROXY,
                    false));
        }
    }

    @Test
    void missingArchitectureOrConstraintCannotBecomeAChoice() throws Exception {
        RegistryIndex index = source("golang", "1.22.8", "");
        assertFalse(index
                .check(HOST,
                    CDN,
                    "go",
                    "linux/arm64",
                    List.of(),
                    Proxy.NO_PROXY,
                    true)
                .architecture());
        assertThrows(BuildException.class, () ->
            index.check(HOST,
                CDN,
                "go",
                TARGET,
                List.of(new ToolRequirement("go", ">=2", "test")),
                Proxy.NO_PROXY,
                false));
    }

    @Test
    void savingReprobesAndNeverPersistsFailedSelection() throws Exception {
        MirrorCatalog catalog = new MirrorCatalog();
        DeploymentProxies proxies = mock(DeploymentProxies.class);
        ToolchainOriginMapper records = mock(ToolchainOriginMapper.class);
        TrustedToolImages images = mock(TrustedToolImages.class);
        when(images.routeForOrigin(HOST)).thenReturn(new TrustedToolImages.Access(HOST, "direct", Proxy.NO_PROXY));
        when(proxies.mirrors()).thenReturn(Map.of("mirror", HOST));
        when(proxies.mirror("mirror")).thenReturn(HOST);
        ReflectionTestUtils.setField(catalog, "approved", proxies);
        ReflectionTestUtils.setField(catalog, "mapper", records);
        ReflectionTestUtils.setField(catalog, "downloads", "mirror=" + CDN);
        catalog.configure();
        MirrorCatalog.Probe request = new MirrorCatalog.Probe("mirror",
            "go",
            TARGET);
        ReflectionTestUtils.setField(catalog,
            "registry",
            source("golang", "1.22.8", "redirect"));
        assertFalse(catalog.probe(request, images, "admin").download());
        ReflectionTestUtils.setField(catalog,
            "registry",
            source("golang", "1.22.8", "layer"));
        assertFalse(catalog.probe(request, images, "admin").download());
        ReflectionTestUtils.setField(catalog,
            "registry",
            source("golang", "1.22.8", ""));
        assertTrue(catalog.probe(request, images, null).download());
        verifyNoInteractions(records);
        assertTrue(catalog.probe(request, images, "admin").download());
        verify(records).choose(eq("mirror"), eq("admin"), anyLong());
    }
}

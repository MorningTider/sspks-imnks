package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.intThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.HttpsURLConnection;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 验证预设文件按原协议下载。失败结果不能包含上游正文。
 */
class DependencyFileVerifierTest {

    private final NetworkRoutes routes = mock(NetworkRoutes.class);
    private final HttpsURLConnection connection = mock(HttpsURLConnection.class);
    private final DependencyFileVerifier verifier =
        new DependencyFileVerifier() {
            @Override
            HttpsURLConnection open(URI uri, Proxy proxy) {
                assertEquals("mirror.example", uri.getHost());
                assertTrue(uri.getPath().startsWith("/prefix/"));
                assertEquals(Proxy.NO_PROXY, proxy);
                return connection;
            }
        };

    private DependencyFileVerifier.Report run(String ecosystem,
        int status,
        String body) throws IOException {
        ReflectionTestUtils.setField(verifier, "network", routes);
        when(routes.dependencyProbeProxy(ecosystem.startsWith("tool-"),
                "@direct")).thenReturn(Proxy.NO_PROXY);
        when(connection.getResponseCode()).thenReturn(status);
        when(connection.getContentLengthLong()).thenReturn(-1L);
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        return verifier
            .start(new Repository("test",
                    ecosystem,
                    "DOMESTIC",
                    "https://mirror.example/prefix",
                    false),
                "@direct",
                DependencyTimeout.DEFAULT)
            .join();
    }

    @Test
    void doesNotAcceptSuccessfulHtmlOrRedirectsAsArtifacts() throws IOException {
        for (String ecosystem : List.of("npm",
            "python",
            "go",
            "maven",
            "maven-check",
            "cargo",
            "nuget",
            "nuget-files",
            "pypi",
            "composer",
            "github-tree",
            "github-zip",
            "tool-npm",
            "tool-pypi",
            "tool-composer",
            "tool-packagist")) {
            DependencyFileVerifier.Report failed = run(ecosystem,
                200,
                "<html>private-error</html>");
            assertFalse(failed.ok(), ecosystem);
            assertFalse(failed.result().contains("private-error"));
            assertEquals(64, failed.sha256().length());
        }
        assertNull(run("python", 302, "bad").sha256());
        assertFalse(run("go", 404, "not found").ok());
        assertFalse(run("cargo", 403, "denied").ok());
    }

    @Test
    void validatesBothNugetFilesOnTheSameProxyAndUsesOnlyKnownPaths() throws IOException {
        String base = "https://mirror.example/prefix";
        String catalog =
            "/v3/catalog0/data/2023.03.08.07.46.17/newtonsoft.json.13.0.3.json";
        String registration = """
        {"catalogEntry":"https://api.nuget.org%s","packageContent":"https://api.nuget.org/v3-flatcontainer/newtonsoft.json/13.0.3/newtonsoft.json.13.0.3.nupkg"}
        """.formatted(catalog);
        String metadata = """
        {"@id":"https://api.nuget.org%s","id":"Newtonsoft.Json","version":"13.0.3","packageSize":2441966,"packageHashAlgorithm":"SHA512","packageHash":"mbJSvHfRxfX3tR/U6n1WU+mWHXswYc+SB/hkOpx8yZZe68hNZGfymJu0cjsaJEkVzCMqePiU6LdIyogqfIn7kg=="}
        """.formatted(catalog);
        Repository repo = new Repository("test",
            "nuget",
            "DOMESTIC",
            base,
            false);
        Proxy selected = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("relay.example", 3128));
        when(routes.dependencyProbeProxy(false, "relay")).thenReturn(selected);
        List<String> paths = new ArrayList<>();
        DependencyFileVerifier probe = new DependencyFileVerifier() {
            @Override
            HttpsURLConnection open(URI target, Proxy proxy) {
                assertSame(selected, proxy);
                paths.add(target.toString());
                return connection;
            }
        };
        ReflectionTestUtils.setField(probe, "network", routes);
        when(connection.getResponseCode()).thenReturn(200);
        when(connection.getContentLengthLong()).thenReturn(-1L);
        when(connection.getContentEncoding()).thenReturn("gzip");
        when(connection.getInputStream()).thenReturn(compressed(registration),
            compressed(metadata));
        DependencyTimeout timeout = new DependencyTimeout(2, 9, 240);
        assertTrue(probe.start(repo, "relay", timeout).join().ok());
        assertEquals(List.of(base +
                    "/v3/registration5-gz-semver2/newtonsoft.json/13.0.3.json",
                base + catalog),
            paths);
        verify(connection, times(2)).setConnectTimeout(9000);
        verify(connection, times(2)).setReadTimeout(intThat(seconds -> seconds > 180000 && seconds <= 240000));
        for (String invalid : List.of(metadata.replace("mbJS", "abJS"),
            metadata.replace("2441966", "0"),
            metadata.replace("api.nuget.org", "elsewhere.example"))) {
            when(connection.getInputStream()).thenReturn(compressed(registration),
                compressed(invalid));
            assertFalse(probe.start(repo, "relay", timeout).join().ok());
        }
        paths.clear();
        when(connection.getInputStream()).thenReturn(compressed(registration.replace("api.nuget.org", "another.example")));
        assertFalse(probe.start(repo, "relay", timeout).join().ok());
        assertEquals(1, paths.size());
        when(connection.getResponseCode()).thenReturn(302);
        assertEquals(302, probe.start(repo, "relay", timeout).join().status());
        assertEquals(2, paths.size());
    }

    private static ByteArrayInputStream compressed(String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    @Test
    void capsParallelFileChecksAndExpiresEvenBeforeConnectionHeadersArrive() throws Exception {
        ReflectionTestUtils.setField(verifier, "network", routes);
        Repository repo = new Repository("test",
            "composer",
            "DOMESTIC",
            "https://mirror.example/prefix",
            false);
        when(routes.dependencyProbeProxy(false, "@direct")).thenReturn(Proxy.NO_PROXY);
        CountDownLatch release = new CountDownLatch(1);
        when(connection.getResponseCode()).thenAnswer(invocation -> {
            release.await(12, TimeUnit.SECONDS);
            return 404;
        });
        DependencyTimeout timeout = new DependencyTimeout(1, 1, 5);
        try {
            List<CompletableFuture<DependencyFileVerifier.Report>> tasks =
                new ArrayList<>();
            for (int i = 0; i < 8; i++) tasks.add(verifier.start(repo, "@direct", timeout));
            assertThrows(ResourceFetchException.class, () ->
                verifier.start(repo, "@direct", timeout));
            assertTrue(tasks
                    .getFirst()
                    .get(8, TimeUnit.SECONDS)
                    .result()
                    .contains("超时"));
        } finally {
            release.countDown();
        }
    }

    @Test
    void validatesPinnedVersionMetadataAndLimitsSize() throws IOException {
        String checksum =
            "8e8829ec2b97fcb05158236984bc252bef902e7b8ff65555a1eeda4ec13fb82b";
        assertTrue(run("tool-composer", 200, checksum + "  composer.phar\n").ok());
        assertFalse(run("tool-composer", 200, checksum + "  another.phar").ok());
        assertFalse(run("tool-composer", 200, "0".repeat(64) + "  composer.phar").ok());
        assertFalse(run("tool-composer", 200, "x".repeat(4 * 1024 * 1024 + 1)).ok());
    }

    @Test
    void usesNoWorkerCredentials() {
        assertFalse(verifier
                .start(new Repository("private",
                        "python",
                        "PRIVATE",
                        "https://private.example",
                        true),
                    "@inherit",
                    DependencyTimeout.DEFAULT)
                .join()
                .ok());
        org.mockito.Mockito.verifyNoInteractions(connection, routes);
    }
}

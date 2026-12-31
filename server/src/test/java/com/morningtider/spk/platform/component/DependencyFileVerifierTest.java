package com.morningtider.spk.platform.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.morningtider.spk.platform.dto.DependencySources.Repository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
        return verifier.verify(new Repository("test",
                ecosystem,
                "DOMESTIC",
                "https://mirror.example/prefix",
                false),
            "@direct");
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
    void validatesPinnedVersionMetadataAndLimitsSize() throws IOException {
        String metadata = """
        {"id":"Newtonsoft.Json","version":"13.0.3","packageHashAlgorithm":"SHA512","packageHash":"mbJSvHfRxfX3tR/U6n1WU+mWHXswYc+SB/hkOpx8yZZe68hNZGfymJu0cjsaJEkVzCMqePiU6LdIyogqfIn7kg=="}
        """;
        assertTrue(run("nuget", 200, metadata).ok());
        assertFalse(run("nuget", 200, metadata.replace("mbJS", "abJS")).ok());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(metadata.getBytes(StandardCharsets.UTF_8));
        }
        when(connection.getContentEncoding()).thenReturn("gzip");
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(bytes.toByteArray()));
        assertTrue(verifier
                .verify(new Repository("test",
                        "nuget",
                        "DOMESTIC",
                        "https://mirror.example/prefix",
                        false),
                    "@direct")
                .ok());
        when(connection.getContentEncoding()).thenReturn(null);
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
                .verify(new Repository("private",
                        "python",
                        "PRIVATE",
                        "https://private.example",
                        true),
                    "@inherit")
                .ok());
        org.mockito.Mockito.verifyNoInteractions(connection, routes);
    }
}

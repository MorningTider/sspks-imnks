package com.morningtider.spk.source.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 通过纯内存响应验证巡检访问范围、体积限制和校验结果。
 */
class ExternalLinkProbeTest {

    private final ExternalLinkProbe probe = new ExternalLinkProbe();
    private final Stub client = new Stub();
    private static final String ALLOWED = "https://one.example/pkg.spk";

    static class Stub extends ExternalCatalogClient {

        int status = 200;
        long length = -1;
        String media = "application/octet-stream";
        int requests;
        boolean disconnected;
        String method;
        ByteArrayInputStream bytes;
        String body = "abc";

        Stub() {
            ReflectionTestUtils.setField(this, "packageHosts", "one.example");
        }

        @Override
        HttpURLConnection connect(URI uri,
            String mediaType) throws IOException {
            requests++;
            return new HttpURLConnection(uri.toURL()) {
                @Override
                public int getResponseCode() {
                    Stub.this.method = getRequestMethod();
                    assertNull(getRequestProperty("Authorization"));
                    return status;
                }

                @Override
                public long getContentLengthLong() {
                    return length;
                }

                @Override
                public String getContentType() {
                    return media;
                }

                @Override
                public void disconnect() {
                    disconnected = true;
                }

                @Override
                public boolean usingProxy() {
                    return false;
                }

                @Override
                public void connect() {
                    throw new AssertionError();
                }

                @Override
                public InputStream getInputStream() {
                    bytes = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                    return bytes;
                }
            };
        }
    }

    private DsmExternalPackageVo sample(String url, int size) {
        return new DsmExternalPackageVo(new ObjectMapper()
                .createObjectNode()
                .put("size", size)
                .put("link", url)
                .put("checksum", "900150983cd24fb0d6963f7d28e17f72"));
    }

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(probe, "client", client);
    }

    @Test
    void requiresApprovedHttpsOriginWithoutTokens() {
        assertEquals("BLOCKED",
            probe.inspect(sample("https://other.example/file.spk", 3)));
        assertEquals("BLOCKED",
            probe.inspect(sample("http://one.example/file.spk", 3)));
        assertEquals("BLOCKED",
            probe.inspect(sample(ALLOWED + "?token=secret", 3)));
        assertEquals(0, client.requests);
    }

    @Test
    void checksSmallDownloadsAndCapsStreamsAtSizePlusOne() {
        DsmExternalPackageVo item = sample(ALLOWED, 3);
        assertEquals("VERIFIED", probe.inspect(item));
        assertEquals("GET", client.method);
        assertTrue(client.disconnected);
        client.body = "xyz";
        assertEquals("DIGEST", probe.inspect(item));
        client.body = "123456789";
        assertEquals("SIZE", probe.inspect(item));
        assertEquals(5, client.bytes.available());
        client.body = "1";
        assertEquals("SIZE", probe.inspect(item));
        client.media = "text/html";
        assertEquals("UNAVAILABLE", probe.inspect(item));
    }

    @Test
    void fullDownloadStreamsLargeResponsesAndEnforcesAllowanceBeforeIo() {
        int length = 1048577;
        DsmExternalPackageVo item = sample(ALLOWED, length);
        long timeout = 1000000000;
        assertEquals("DEFERRED",
            probe.verify(item, length - 1, timeout).reason());
        assertEquals("DEFERRED", probe.verify(item, length, 0).reason());
        assertEquals("BLOCKED",
            probe
                .verify(sample(ALLOWED + "?token=secret", 3), length, timeout)
                .reason());
        assertEquals(0, client.requests);
        client.body = "a".repeat(length);
        ExternalLinkProbe.Result checked = probe.verify(item,
            length + 1,
            timeout);
        assertEquals("DIGEST", checked.reason());
        assertEquals(length, checked.bytes());
        assertEquals("GET", client.method);
        assertTrue(client.disconnected);
        client.body += "too long";
        assertEquals("NEEDS_MARGIN",
            probe.verify(item, length, timeout).reason());
        ExternalLinkProbe.Result overflow = probe.verify(item,
            length + 1,
            timeout);
        assertEquals("SIZE", overflow.reason());
        assertEquals(length + 1, overflow.bytes());
    }

    @Test
    void headRejectsMismatchedSizeAndNeverFollowsRedirectsOrRetries() {
        DsmExternalPackageVo item = sample(ALLOWED, 1048577);
        assertEquals("HEAD_ONLY", probe.inspect(item));
        assertEquals("HEAD", client.method);
        client.length = 1048577;
        assertEquals("HEAD_SIZE", probe.inspect(item));
        client.length = 100;
        assertEquals("SIZE", probe.inspect(item));
        client.status = 302;
        assertEquals("UNAVAILABLE", probe.inspect(item));
        client.status = 429;
        assertEquals("LIMITED", probe.inspect(item));
        assertNull(client.bytes);
        assertEquals(5, client.requests);
    }
}

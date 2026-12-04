package com.morningtider.spk.source.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.source.exception.ExternalSourceException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class ExternalCatalogClientTest {

    private static final URI PACKAGE = URI.create("https://packages.example/file.spk");

    @TempDir
    private Path directory;

    @Test
    void resumesAnInterruptedDownloadOnlyAtTheVerifiedOffset() throws IOException {
        DownloadResponse initial = new DownloadResponse(200, 6, null, "abc");
        DownloadResponse resumed = new DownloadResponse(206,
            3,
            "bytes 3-5/6",
            "def");
        Path target = Files.createFile(directory.resolve("partial.spk"));

        client(initial, resumed).download(PACKAGE,
            target,
            6L,
            "fixture-download-token");

        assertNull(initial.getRequestProperty("Range"));
        assertEquals("Bearer fixture-download-token",
            initial.getRequestProperty("Authorization"));
        assertEquals("Bearer fixture-download-token",
            resumed.getRequestProperty("Authorization"));
        assertEquals("bytes=3-", resumed.getRequestProperty("Range"));
        assertEquals("abcdef", Files.readString(target));
    }

    @Test
    void replacesThePartialFileWhenTheOriginReturnsAFullResponse() throws IOException {
        DownloadResponse initial = new DownloadResponse(200, 6, null, "abc");
        DownloadResponse restarted = new DownloadResponse(200,
            6,
            null,
            "ABCDEF");
        Path target = Files.createFile(directory.resolve("restart.spk"));

        client(initial, restarted).download(PACKAGE, target, 6L);

        assertEquals("bytes=3-", restarted.getRequestProperty("Range"));
        assertEquals("ABCDEF", Files.readString(target));
    }

    @Test
    void rejectsPartialResponsesWithAnUnexpectedRange() throws IOException {
        DownloadResponse initial = new DownloadResponse(200, 6, null, "abc");
        DownloadResponse invalid = new DownloadResponse(206,
            3,
            "bytes 2-4/6",
            "cde");
        Path target = Files.createFile(directory.resolve("bad-range.spk"));

        ExternalSourceException failure = assertThrows(ExternalSourceException.class,
            () -> client(initial, invalid).download(PACKAGE, target, 6L));

        assertEquals("0060006", failure.getErrorCode());
        assertEquals("abc", Files.readString(target));
    }

    @Test
    void sendsDirectoryTokenAndReportsAuthenticationRejection() throws IOException {
        DownloadResponse allowed = new DownloadResponse(200, 2, null, "{}");
        DownloadResponse denied = new DownloadResponse(401, 0, null, "");
        ExternalCatalogClient client = client(allowed, denied);
        assertEquals("{}",
            new String(client.fetch(PACKAGE, "fixture-token"),
                StandardCharsets.UTF_8));
        assertEquals("Bearer fixture-token",
            allowed.getRequestProperty("Authorization"));
        assertEquals("0060012",
            assertThrows(ExternalSourceException.class, () ->
                client.fetch(PACKAGE)).getErrorCode());
        assertNull(denied.getRequestProperty("Authorization"));
    }

    @Test
    void distinguishesRateLimitedCatalogsAndDoesNotRetryLimitedDownloads() throws IOException {
        DownloadResponse limited = new DownloadResponse(429, 0, null, "");
        assertEquals("0060017",
            assertThrows(ExternalSourceException.class, () ->
                client(limited).fetch(PACKAGE)).getErrorCode());

        DownloadResponse first = new DownloadResponse(200, 6, null, "abc");
        DownloadResponse limitedResume = new DownloadResponse(429, 0, null, "");
        Path target = Files.createFile(directory.resolve("rate-limited.spk"));
        assertEquals("0060017",
            assertThrows(ExternalSourceException.class, () ->
                client(first, limitedResume).download(PACKAGE, target, 6L)).getErrorCode());
        assertEquals("bytes=3-", limitedResume.getRequestProperty("Range"));
        assertEquals("abc", Files.readString(target));
    }

    private ExternalCatalogClient client(DownloadResponse... responses) {
        Queue<DownloadResponse> pending = new ArrayDeque<>(List.of(responses));
        ExternalCatalogClient client = new ExternalCatalogClient() {
            @Override
            HttpURLConnection connect(URI uri, String mediaType) {
                assertEquals(PACKAGE, uri);
                return pending.remove();
            }
        };
        ReflectionTestUtils.setField(client,
            "packageHosts",
            "packages.example");
        ReflectionTestUtils.setField(client,
            "configuredHosts",
            "packages.example");
        return client;
    }

    private static final class DownloadResponse extends HttpURLConnection {

        private final long length;
        private final String range;
        private final byte[] payload;

        DownloadResponse(int status,
            long length,
            String range,
            String payload) throws IOException {
            super(PACKAGE.toURL());
            this.responseCode = status;
            this.length = length;
            this.range = range;
            this.payload = payload.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public int getResponseCode() {
            return responseCode;
        }

        @Override
        public long getContentLengthLong() {
            return length;
        }

        @Override
        public String getHeaderField(String name) {
            return "Content-Range".equals(name) ? range : null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(payload);
        }

        @Override
        public void disconnect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void connect() {}
    }
}

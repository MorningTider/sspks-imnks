package com.morningtider.spk.upstream.component;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 验证 GitHub 附件在网络抖动后的重试和暂存内容。
 */
class GithubAssetDownloaderTest {

    private static final String URL =
        "https://github.com/example/project/releases/download/v1/a.tar.gz";
    private static final String API_URL =
        "https://api.github.com/repos/example/project/releases/assets/123";
    private static final int LARGE_SIZE = 32 * 1024 * 1024 + 3;

    @TempDir
    private Path directory;

    @Test
    void rewritesThePartialFileAfterAReadTimeout() throws Exception {
        byte[] content = "official asset".getBytes(StandardCharsets.UTF_8);
        AssetConnection interrupted = new AssetConnection(content.length,
            new InputStream() {
                private boolean started;

                @Override
                public int read() throws IOException {
                    if (!started) {
                        started = true;
                        return 'x';
                    }
                    throw new SocketTimeoutException();
                }
            });
        AssetConnection complete = new AssetConnection(content.length,
            new ByteArrayInputStream(content));
        Path target = directory.resolve("asset");
        downloader(List.of(interrupted, complete)).download(asset(content.length),
            target);
        assertArrayEquals(content, Files.readAllBytes(target));
        assertTrue(interrupted.disconnected);
        assertTrue(complete.disconnected);
    }

    @Test
    void stopsAfterTheBoundedNumberOfConnectionTimeouts() throws Exception {
        AssetConnection first = new AssetConnection(10, null);
        AssetConnection second = new AssetConnection(10, null);
        AssetConnection third = new AssetConnection(10, null);
        Path target = directory.resolve("asset");
        GithubAssetDownloader downloader = downloader(List.of(first, second, third));
        assertThrows(SocketTimeoutException.class, () ->
            downloader.download(asset(10), target));
        assertTrue(first.disconnected);
        assertTrue(second.disconnected);
        assertTrue(third.disconnected);
    }

    @Test
    void opensTheOfficialAttachmentApiAndFollowsItsBinaryRedirect() throws Exception {
        byte[] content = "official asset".getBytes(StandardCharsets.UTF_8);
        String binaryUrl =
            "https://release-assets.githubusercontent.com/attachment";
        GithubAssetDownloader downloader = new GithubAssetDownloader() {
            @Override
            protected HttpURLConnection openConnection(URI uri) throws IOException {
                if (API_URL.equals(uri.toString())) {
                    return new AssetConnection(0, null) {
                        @Override
                        public int getResponseCode() {
                            assertEquals("application/octet-stream",
                                getRequestProperty("Accept"));
                            return 302;
                        }

                        @Override
                        public String getHeaderField(String name) {
                            return "Location".equals(name) ? binaryUrl : null;
                        }
                    };
                }
                assertEquals(binaryUrl, uri.toString());
                return new AssetConnection(content.length,
                    new ByteArrayInputStream(content));
            }
        };
        Path target = directory.resolve("api-asset");
        downloader.download(apiAsset(content.length), target);
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void fallsBackToTheBrowserEndpointWhenTheApiReturnsMetadata() throws Exception {
        byte[] content = "official asset".getBytes(StandardCharsets.UTF_8);
        GithubAssetDownloader downloader = new GithubAssetDownloader() {
            @Override
            protected HttpURLConnection openConnection(URI uri) throws IOException {
                if (API_URL.equals(uri.toString())) {
                    return new AssetConnection(content.length,
                        new ByteArrayInputStream(content)) {
                        @Override
                        public String getContentType() {
                            return "application/json; charset=utf-8";
                        }
                    };
                }
                assertEquals(URL, uri.toString());
                return new AssetConnection(content.length,
                    new ByteArrayInputStream(content));
            }
        };
        Path target = directory.resolve("browser-asset");
        downloader.download(apiAsset(content.length), target);
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void combinesRangesAndResumesAnInterruptedRange() throws Exception {
        byte[] content = largeContent();
        RangeDownloader downloader = new RangeDownloader(content, true, false);
        Path target = directory.resolve("ranged-asset");
        downloader.download(largeAsset(content), target);

        assertArrayEquals(content, Files.readAllBytes(target));
        assertTrue(downloader.requested.contains("bytes=4096-" + (LARGE_SIZE / 6 - 1)));
        assertEquals(8, downloader.requested.size());
    }

    @Test
    void usesAFullResponseWhenTheServerIgnoresTheProbe() throws Exception {
        byte[] content = largeContent();
        RangeDownloader downloader = new RangeDownloader(content, false, false);
        Path target = directory.resolve("full-asset");
        downloader.download(largeAsset(content), target);

        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(Set.of("bytes=0-0", "full"), downloader.requested);
    }

    @Test
    void rejectsARangeWithTheWrongOffset() throws IOException {
        byte[] content = largeContent();
        RangeDownloader downloader = new RangeDownloader(content, true, true);
        Path target = directory.resolve("mismatched-asset");
        assertThrows(UpstreamException.class, () ->
            downloader.download(largeAsset(content), target));
    }

    @Test
    void preservesFinishedRangesAndResumesPartialBytesInAnotherDownload() throws Exception {
        byte[] content = largeContent();
        UpstreamAssetDto asset = largeAsset(content);
        Path storage = directory.resolve("artifacts");
        Path target = directory.resolve("retry");
        RangeDownloader first = new RangeDownloader(content, true, false);
        first.blockFirstPart = true;
        ReflectionTestUtils.setField(first, "storage", storage.toString());
        assertThrows(SocketTimeoutException.class, () ->
            first.download(asset, target));

        RangeDownloader retry = new RangeDownloader(content, true, false);
        ReflectionTestUtils.setField(retry, "storage", storage.toString());
        retry.download(asset, target);
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(Set.of("bytes=0-0", "bytes=4096-" + (LARGE_SIZE / 6 - 1)),
            retry.requested);
        assertTrue(Files.notExists(storage
                    .resolve("release-transfer")
                    .resolve(asset.digest().substring(7) + "-" + asset.size())));
    }

    @Test
    void streamsAnOfficialSourceArchiveWithoutContentLengthAndEnforcesTheLimit() throws Exception {
        byte[] bytes = "official fixed source archive".getBytes(StandardCharsets.UTF_8);
        String commit = "a".repeat(40);
        AssetConnection connection = new AssetConnection(-1,
            new ByteArrayInputStream(bytes));
        GithubAssetDownloader downloader = new GithubAssetDownloader() {
            @Override
            protected HttpURLConnection openConnection(URI uri) {
                assertEquals("https://codeload.github.com/example/project/tar.gz/" +
                        commit,
                    uri.toString());
                return connection;
            }
        };
        Path target = directory.resolve("source");
        downloader.downloadSource("example",
            "project",
            commit,
            target,
            bytes.length);
        assertArrayEquals(bytes, Files.readAllBytes(target));

        AssetConnection oversized = new AssetConnection(-1,
            new ByteArrayInputStream(bytes));
        assertThrows(UpstreamException.class, () ->
            downloader(List.of(oversized)).downloadSource("example",
                "project",
                commit,
                target,
                bytes.length - 1));
        assertTrue(oversized.disconnected);
    }

    private UpstreamAssetDto asset(long size) {
        return new UpstreamAssetDto("a.tar.gz", size, null, URL);
    }

    private UpstreamAssetDto apiAsset(long size) {
        return new UpstreamAssetDto("a.tar.gz",
            size,
            null,
            URL,
            "123",
            API_URL);
    }

    private UpstreamAssetDto largeAsset(byte[] content) {
        String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
        return new UpstreamAssetDto("a.tar.gz",
            LARGE_SIZE,
            "sha256:" + digest,
            URL);
    }

    private byte[] largeContent() {
        byte[] content = new byte[LARGE_SIZE];
        new Random(0).nextBytes(content);
        return content;
    }

    private GithubAssetDownloader downloader(List<HttpURLConnection> responses) {
        Queue<HttpURLConnection> pending = new ArrayDeque<>(responses);
        return new GithubAssetDownloader() {
            @Override
            protected HttpURLConnection openConnection(URI uri) {
                return pending.remove();
            }
        };
    }

    private static class AssetConnection extends HttpURLConnection {

        private final long length;
        private final InputStream content;
        private boolean disconnected;

        private AssetConnection(long length,
            InputStream content) throws IOException {
            super(URI.create(URL).toURL());
            this.length = length;
            this.content = content;
        }

        @Override
        public int getResponseCode() throws IOException {
            if (content == null) throw new SocketTimeoutException();
            return 200;
        }

        @Override
        public long getContentLengthLong() {
            return length;
        }

        @Override
        public InputStream getInputStream() {
            return content;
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
        public void connect() {}
    }

    private static final class RangeDownloader extends GithubAssetDownloader {

        private final byte[] content;
        private final boolean supportsRanges;
        private final boolean wrongOffset;
        private final Set<String> requested = ConcurrentHashMap.newKeySet();
        private boolean blockFirstPart;

        private RangeDownloader(byte[] content,
            boolean supportsRanges,
            boolean wrongOffset) {
            this.content = content;
            this.supportsRanges = supportsRanges;
            this.wrongOffset = wrongOffset;
        }

        @Override
        protected HttpURLConnection openConnection(URI uri) throws IOException {
            return new AssetConnection(-1, null) {
                private int start;
                private int end;

                @Override
                public int getResponseCode() {
                    String range = getRequestProperty("Range");
                    requested.add(range == null ? "full" : range);
                    if (!supportsRanges || range == null) {
                        start = 0;
                        end = content.length;
                        return 200;
                    }
                    String[] bounds = range
                        .substring("bytes=".length())
                        .split("-");
                    start = Integer.parseInt(bounds[0]);
                    end = Integer.parseInt(bounds[1]) + 1;
                    return 206;
                }

                @Override
                public String getHeaderField(String name) {
                    if (!"Content-Range".equals(name)) {
                        return null;
                    }
                    int first = wrongOffset && end > 1 ? start + 1 : start;
                    return ("bytes " +
                        first +
                        "-" +
                        (end - 1) +
                        "/" +
                        content.length);
                }

                @Override
                public long getContentLengthLong() {
                    return end - start;
                }

                @Override
                public InputStream getInputStream() {
                    if (blockFirstPart && start > 0 && end == LARGE_SIZE / 6) {
                        return new InputStream() {
                            @Override
                            public int read() throws IOException {
                                throw new SocketTimeoutException();
                            }
                        };
                    }
                    if (supportsRanges && start == 0 && end > 1) {
                        return new InputStream() {
                            private boolean interrupted;

                            @Override
                            public int read(byte[] buffer,
                                int offset,
                                int length) throws IOException {
                                if (interrupted) {
                                    throw new SocketTimeoutException();
                                }
                                System.arraycopy(content,
                                    0,
                                    buffer,
                                    offset,
                                    4096);
                                interrupted = true;
                                return 4096;
                            }

                            @Override
                            public int read() {
                                throw new AssertionError();
                            }
                        };
                    }
                    return new ByteArrayInputStream(content,
                        start,
                        end - start);
                }
            };
        }
    }
}

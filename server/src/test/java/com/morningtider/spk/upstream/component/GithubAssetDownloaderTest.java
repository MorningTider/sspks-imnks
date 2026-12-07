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
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 GitHub 附件在网络抖动后的重试和暂存内容。
 */
class GithubAssetDownloaderTest {

    private static final String URL =
        "https://github.com/example/project/releases/download/v1/a.tar.gz";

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

    private GithubAssetDownloader downloader(List<HttpURLConnection> responses) {
        Queue<HttpURLConnection> pending = new ArrayDeque<>(responses);
        return new GithubAssetDownloader() {
            @Override
            protected HttpURLConnection openConnection(URI uri) {
                return pending.remove();
            }
        };
    }

    private static final class AssetConnection extends HttpURLConnection {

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
}

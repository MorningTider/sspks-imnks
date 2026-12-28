package com.morningtider.spk.upstream.component;

import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import jakarta.annotation.Resource;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 下载由 GitHub 发行版指向的受限大小附件。
 */
@Component
public class GithubAssetDownloader {

    @Resource
    private NetworkRoutes networkRoutes;

    private static final String API_HOST = "api.github.com";
    private static final String API_ASSET_PATH =
        "/repos/[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+/releases/assets/[1-9][0-9]{0,18}";
    private static final Set<String> HOSTS = Set.of("github.com",
        API_HOST,
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com");
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private static final long PARALLEL_MIN_BYTES = 32L * 1024 * 1024;
    private static final int PARALLEL_PARTS = 6;
    private static final int MAX_ATTEMPTS = 3;
    private static final long DOWNLOAD_DEADLINE_NANOS = Duration.ofMinutes(10).toNanos();

    @Value("${platform.storage}")
    private String storage;

    /**
     * 跟随经逐跳校验的 HTTPS 重定向，把附件流式写入暂存文件。
     *
     * @param asset GitHub 发行附件
     * @param target 平台创建的暂存文件
     * @throws IOException 连接或读写失败时抛出
     */
    // prettier-ignore
    public void download(UpstreamAssetDto asset, Path target) throws IOException {
        if (asset.size() <= 0 || asset.size() > MAX_BYTES) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
        }
        long started = System.nanoTime();
        if (asset.size() < PARALLEL_MIN_BYTES || asset.digest() == null ||
            !asset.digest().matches("sha256:[a-fA-F0-9]{64}")) {
            downloadFromEitherEndpoint(asset, target, started, null);
            return;
        }
        String digest = asset.digest().substring(7).toLowerCase(Locale.ROOT);
        if (storage != null) {
            GithubAssetResumeStore.use(Path.of(storage).resolve("release-transfer"),
                digest,
                asset.size(),
                parts -> downloadVerified(asset, target, started, parts, digest));
            return;
        }
        Path parts = Files.createTempDirectory(target.toAbsolutePath().getParent(), "release-transfer-");
        try {
            downloadVerified(asset, target, started, parts, digest);
        } finally {
            GithubAssetResumeStore.remove(parts);
        }
    }

    // prettier-ignore
    private void downloadVerified(UpstreamAssetDto asset, Path target, long started, Path parts, String digest) throws IOException {
        downloadFromEitherEndpoint(asset, target, started, parts);
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
        try (InputStream input = new DigestInputStream(Files.newInputStream(target), sha256)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        if (!digest.equals(HexFormat.of().formatHex(sha256.digest()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
    }

    // prettier-ignore
    private void downloadFromEitherEndpoint(UpstreamAssetDto asset, Path target, long started, Path parts) throws IOException {
        if (asset.apiDownloadUrl() != null) {
            try {
                downloadFrom(asset, URI.create(asset.apiDownloadUrl()), target, started, parts);
                return;
            } catch (SocketTimeoutException | SocketException | EOFException failure) {
                checkDeadline(started);
            } catch (UpstreamException failure) {
                if (!UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE.getCode().equals(failure.getErrorCode())) {
                    throw failure;
                }
            }
        }
        downloadFrom(asset, URI.create(asset.downloadUrl()), target, started, parts);
    }

    // prettier-ignore
    private void downloadFrom(UpstreamAssetDto asset, URI endpoint, Path target, long started, Path parts) throws IOException {
        if (parts != null) {
            URI ranges = probeRanges(endpoint, asset.size(), started);
            if (ranges != null) {
                downloadRanges(ranges, asset.size(), target, started, parts);
                return;
            }
        }
        for (int attempt = 1; ; attempt++) {
            checkDeadline(started);
            try {
                downloadAttempt(endpoint, asset.size(), target, started);
                return;
            } catch (SocketTimeoutException | SocketException | EOFException failure) {
                if (attempt == MAX_ATTEMPTS || System.nanoTime() - started >= DOWNLOAD_DEADLINE_NANOS) {
                    throw failure;
                }
            }
        }
    }

    /**
     * 下载公开仓库在固定提交上的官方源码归档。
     *
     * @param owner 已校验的仓库所有者
     * @param repository 已校验的仓库名称
     * @param commit 固定提交 SHA
     * @param target 调用方管理的暂存文件
     * @param limit 允许下载的最大字节数
     * @throws IOException 响应读取或暂存失败时抛出
     */
    public void downloadSource(String owner,
        String repository,
        String commit,
        Path target,
        long limit) throws IOException {
        if (!owner.matches("[a-zA-Z0-9-]{1,39}") ||
            !repository.matches("[a-zA-Z0-9_.-]{1,100}") ||
            Set.of(".", "..").contains(repository) ||
            !commit.matches("[a-f0-9]{40}") ||
            limit <= 0) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        URI uri = URI.create("https://codeload.github.com/" +
                owner +
                "/" +
                repository +
                "/tar.gz/" +
                commit);
        long started = System.nanoTime();
        HttpURLConnection connection = openConnection(uri);
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Accept-Encoding", "identity");
        try {
            long length = connection.getContentLengthLong();
            if (connection.getResponseCode() != 200 ||
                length > limit ||
                (connection.getContentEncoding() != null &&
                    !"identity".equalsIgnoreCase(connection.getContentEncoding()))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            try (InputStream input = connection.getInputStream();
                OutputStream output = Files.newOutputStream(target)) {
                long size = 0;
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    if (size > limit ||
                        System.nanoTime() - started >= DOWNLOAD_DEADLINE_NANOS) {
                        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
                    }
                    output.write(buffer, 0, count);
                }
                if (size == 0 || (length >= 0 && size != length)) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private URI probeRanges(URI endpoint,
        long size,
        long started) throws IOException {
        for (int attempt = 1; ; attempt++) {
            checkDeadline(started);
            try {
                return probeRange(endpoint, size, started);
            } catch (SocketTimeoutException
                | SocketException
                | EOFException failure) {
                if (attempt == MAX_ATTEMPTS) {
                    return null;
                }
            }
        }
    }

    private URI probeRange(URI endpoint,
        long size,
        long started) throws IOException {
        ByteRange probe = new ByteRange(0, 1, size);
        HttpURLConnection connection = openAssetResponse(endpoint,
            probe.header());
        try {
            int status = connection.getResponseCode();
            if (status == 200) {
                return null;
            }
            if (status != 206) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            verifyRange(connection, probe);
            writeBody(connection,
                OutputStream.nullOutputStream(),
                probe.size(),
                started);
            return URI.create(connection.getURL().toExternalForm());
        } finally {
            connection.disconnect();
        }
    }

    private void downloadRanges(URI endpoint,
        long size,
        Path target,
        long started,
        Path parts) throws IOException {
        List<Callable<Void>> downloads = new ArrayList<>(PARALLEL_PARTS);
        for (int index = 0; index < PARALLEL_PARTS; index++) {
            ByteRange range = new ByteRange((size * index) / PARALLEL_PARTS,
                (size * (index + 1)) / PARALLEL_PARTS,
                size);
            Path complete = parts.resolve(index + ".ready");
            if (Files.isRegularFile(complete) &&
                Files.size(complete) == range.size()) {
                continue;
            }
            Path partial = parts.resolve(index + ".part");
            downloads.add(() -> {
                downloadRange(endpoint, range, partial, started);
                Files.move(partial,
                    complete,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
                return null;
            });
        }
        try (ExecutorService executor = Executors.newFixedThreadPool(PARALLEL_PARTS)) {
            long remaining =
                DOWNLOAD_DEADLINE_NANOS - (System.nanoTime() - started);
            for (Future<Void> result : executor.invokeAll(downloads,
                remaining,
                TimeUnit.NANOSECONDS)) {
                if (result.isCancelled()) {
                    throw new SocketTimeoutException("GitHub asset download deadline exceeded");
                }
                result.get();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException(exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof IOException failure) {
                throw failure;
            }
            if (exception.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw new IOException(exception.getCause());
        }
        try (OutputStream output = Files.newOutputStream(target)) {
            for (int index = 0; index < PARALLEL_PARTS; index++) {
                Files.copy(parts.resolve(index + ".ready"), output);
            }
        }
    }

    private void downloadRange(URI endpoint,
        ByteRange range,
        Path target,
        long started) throws IOException {
        try (FileChannel file = FileChannel.open(target,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE)) {
            if (file.size() > range.size()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
            file.position(Math.min(file.size(), range.size() - 1));
            for (int attempt = 1; ; attempt++) {
                checkDeadline(started);
                ByteRange remaining = new ByteRange(range.start() + file.position(),
                    range.end(),
                    range.total());
                try {
                    HttpURLConnection connection = openAssetResponse(endpoint,
                        remaining.header());
                    try {
                        verifyRange(connection, remaining);
                        writeBody(connection,
                            Channels.newOutputStream(file),
                            remaining.size(),
                            started);
                        return;
                    } finally {
                        connection.disconnect();
                    }
                } catch (SocketTimeoutException
                    | SocketException
                    | EOFException failure) {
                    if (attempt == MAX_ATTEMPTS) {
                        throw failure;
                    }
                    file.position(Math.min(file.position(), range.size() - 1));
                }
            }
        }
    }

    private void verifyRange(HttpURLConnection connection,
        ByteRange range) throws IOException {
        if (connection.getResponseCode() != 206 ||
            !range
                .contentRange()
                .equals(connection.getHeaderField("Content-Range"))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
    }

    // prettier-ignore
    private void downloadAttempt(URI endpoint, long size, Path target, long started) throws IOException {
        HttpURLConnection connection = openAssetResponse(endpoint, null);
        try {
            if (connection.getResponseCode() != 200) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            try (OutputStream output = Files.newOutputStream(target)) {
                writeBody(connection, output, size, started);
            }
        } finally {
            connection.disconnect();
        }
    }

    // prettier-ignore
    private HttpURLConnection openAssetResponse(URI uri, String range) throws IOException {
        for (int redirects = 0; redirects <= 4; redirects++) {
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost())
                    || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    || (API_HOST.equals(uri.getHost()) && !uri.getRawPath().matches(API_ASSET_PATH))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            HttpURLConnection connection = openConnection(uri);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(range == null ? 5000 : 12000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (API_HOST.equals(uri.getHost())) {
                connection.setRequestProperty("Accept", "application/octet-stream");
                connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            }
            if (range != null) {
                connection.setRequestProperty("Range", range);
            }
            boolean returned = false;
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) break;
                    uri = uri.resolve(location);
                    continue;
                }
                if (API_HOST.equals(uri.getHost()) && connection.getContentType() != null
                        && connection.getContentType().startsWith("application/json")) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
                }
                returned = true;
                return connection;
            } finally {
                if (!returned) {
                    connection.disconnect();
                }
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
    }

    /**
     * 打开当前已通过来源校验的 HTTPS 地址。
     */
    protected HttpURLConnection openConnection(URI uri) throws IOException {
        Proxy route = networkRoutes == null ? null : networkRoutes.github();
        return (HttpURLConnection) (route == null
                ? uri.toURL().openConnection()
                : uri.toURL().openConnection(route));
    }

    // prettier-ignore
    private void writeBody(HttpURLConnection connection
            , OutputStream output
            , long size
            , long started) throws IOException {
        long contentLength = connection.getContentLengthLong();
        if ((contentLength >= 0 && contentLength != size) ||
            (connection.getContentEncoding() != null &&
                !"identity".equalsIgnoreCase(connection.getContentEncoding()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        try (InputStream input = connection.getInputStream()) {
            long written = 0;
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkDeadline(started);
                written += count;
                if (written > size) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                }
                output.write(buffer, 0, count);
            }
            if (written != size) {
                throw new EOFException("GitHub asset connection closed before all bytes arrived");
            }
        }
    }

    private void checkDeadline(long started) throws IOException {
        if (Thread.currentThread().isInterrupted() ||
            System.nanoTime() - started >= DOWNLOAD_DEADLINE_NANOS) {
            throw new SocketTimeoutException("GitHub asset download deadline exceeded");
        }
    }

    private record ByteRange(long start, long end, long total) {
        long size() {
            return end - start;
        }

        String header() {
            return "bytes=" + start + "-" + (end - 1);
        }

        String contentRange() {
            return "bytes " + start + "-" + (end - 1) + "/" + total;
        }
    }
}

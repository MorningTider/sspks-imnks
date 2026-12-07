package com.morningtider.spk.upstream.component;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 下载由 GitHub 发行版指向的受限大小附件。
 */
@Component
public class GithubAssetDownloader {

    private static final Set<String> HOSTS = Set.of("github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com");
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 3;
    private static final long DOWNLOAD_DEADLINE_NANOS = Duration.ofMinutes(10).toNanos();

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
        for (int attempt = 1; ; attempt++) {
            try {
                downloadAttempt(asset, target, started);
                return;
            } catch (SocketTimeoutException | SocketException failure) {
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

    // prettier-ignore
    private void downloadAttempt(UpstreamAssetDto asset, Path target, long started) throws IOException {
        URI uri = URI.create(asset.downloadUrl());
        for (int redirects = 0; redirects <= 4; redirects++) {
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost())
                    || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            }
            HttpURLConnection connection = openConnection(uri);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) break;
                    uri = uri.resolve(location);
                    continue;
                }
                if (status == 200) {
                    writeBody(connection, target, asset.size(), started);
                    return;
                }
                break;
            } finally {
                connection.disconnect();
            }
        }
        throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
    }

    /**
     * 打开当前已通过来源校验的 HTTPS 地址。
     */
    protected HttpURLConnection openConnection(URI uri) throws IOException {
        return (HttpURLConnection) uri.toURL().openConnection();
    }

    // prettier-ignore
    private void writeBody(HttpURLConnection connection
            , Path target
            , long size
            , long started) throws IOException {
        long contentLength = connection.getContentLengthLong();
        if (contentLength >= 0 && contentLength != size) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        try (InputStream input = connection.getInputStream();
                OutputStream output = Files.newOutputStream(target)) {
            long written = 0;
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (System.nanoTime() - started >= DOWNLOAD_DEADLINE_NANOS) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
                }
                written += count;
                if (written > size) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                }
                output.write(buffer, 0, count);
            }
            if (written != size) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
        }
    }
}

package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.dto.DependencySources.Repository;
import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Component;

/**
 * 在平台端按已授权路径下载公开样本。只返回检测结论和摘要，禁止携带私仓凭据或执行内容。
 */
@Component
public class DependencyFileVerifier {

    private static final int LIMIT = 4 * 1024 * 1024;

    @Resource
    private NetworkRoutes network;

    /**
     * 本次独立验证的状态与下载统计。
     */
    public record Report(boolean ok,
        String result,
        Integer status,
        int bytes,
        long elapsedMillis,
        String sha256,
        String sample) {}

    HttpsURLConnection open(URI uri, Proxy proxy) throws IOException {
        return (HttpsURLConnection) uri
            .toURL()
            .openConnection(proxy == null ? Proxy.NO_PROXY : proxy);
    }

    private final Semaphore permits = new Semaphore(8);

    /**
     * 仅接受已解析来源，手动文件验证共用并发限制和单站总时限。
     *
     * @param source 已授权的依赖源
     * @param proxyId 已授权代理或继承设置
     * @param timeout 生态检测预算
     * @return 本次验证结果
     */
    public CompletableFuture<Report> start(Repository source,
        String proxyId,
        DependencyTimeout timeout) {
        DependencySamples sample = DependencySamples.select(source.ecosystem());
        if (source.credential()) return CompletableFuture.completedFuture(new Report(false,
                "需由 Worker 使用私仓凭据验证，平台未发起请求",
                null,
                0,
                0,
                null,
                sample.path()));
        Proxy proxy = network.dependencyProbeProxy(source.ecosystem().startsWith("tool-"),
            proxyId);
        if (!permits.tryAcquire()) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_CHECK_BUSY);
        long start = System.nanoTime();
        CompletableFuture<Report> result = new CompletableFuture<>();
        Thread worker = Thread.ofVirtual()
            .name("dependency-sample")
            .start(() -> {
                try {
                    result.complete(verify(source, sample, proxy, timeout, start));
                } catch (RuntimeException failure) {
                    result.complete(new Report(false,
                            "样本验证失败",
                            null,
                            0,
                            elapsed(start),
                            null,
                            sample.path()));
                } finally {
                    permits.release();
                }
            });
        // Socket 的单次读取超时不能约束持续缓慢传输或域名解析，整条链还受同一截止时间约束。
        Report expired = new Report(false,
            "文件验证超时",
            null,
            0,
            timeout.fileSeconds() * 1000L,
            null,
            sample.path());
        result
            .completeOnTimeout(expired, timeout.fileSeconds(), TimeUnit.SECONDS)
            .thenAccept(report -> {
                if (report == expired) worker.interrupt();
            });
        return result;
    }

    private Report verify(Repository source,
        DependencySamples sample,
        Proxy proxy,
        DependencyTimeout timeout,
        long start) {
        long deadline = start + TimeUnit.SECONDS.toNanos(timeout.fileSeconds());
        boolean nuget = "nuget".equals(source.ecosystem());
        String catalog = null;
        if (nuget) {
            Transfer registration = fetch(source,
                DependencySamples.nugetRegistration(),
                proxy,
                timeout,
                deadline);
            if (registration.bytes() == null) return registration.report(start);
            catalog = DependencySamples.nugetEntry(registration.bytes(),
                source.base());
            if (catalog == null) return registration.rejected(start,
                "NuGet 注册记录中的目录或包路径与预期不符");
        }
        Transfer reply = fetch(source, sample, proxy, timeout, deadline);
        if (reply.bytes() == null) return reply.report(start);
        String digest = reply.digest();
        if (!sample.matches(source.ecosystem(), reply.bytes(), digest, catalog)) return reply.rejected(start,
            "内容与预期不符，检查镜像路径和同步状态");
        String success = nuget
            ? "注册记录和目录摘要核验通过"
            : sample.expected() == null
              ? "版本记录核验通过"
              : "文件摘要核验通过";
        return new Report(true,
            success,
            200,
            reply.bytes().length,
            elapsed(start),
            digest,
            sample.path());
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private record Transfer(String path,
        Integer status,
        byte[] bytes,
        String message) {
        private String digest() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        private Report report(long start) {
            return new Report(false,
                message,
                status,
                0,
                elapsed(start),
                null,
                path);
        }

        private Report rejected(long start, String reason) {
            return new Report(false,
                reason,
                status,
                bytes.length,
                elapsed(start),
                digest(),
                path);
        }
    }

    private static int remaining(long deadline) throws SocketTimeoutException {
        long millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (millis <= 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
        return (int) millis;
    }

    private Transfer fetch(Repository source,
        DependencySamples sample,
        Proxy proxy,
        DependencyTimeout timeout,
        long deadline) {
        HttpsURLConnection request = null;
        String result;
        Integer status = null;
        try {
            request = open(URI.create(source.base() + sample.path()), proxy);
            request.setConnectTimeout(Math.min(timeout.connectSeconds() * 1000, remaining(deadline)));
            request.setReadTimeout(remaining(deadline));
            request.setInstanceFollowRedirects(false);
            request.setUseCaches(false);
            boolean nuget = "nuget".equals(source.ecosystem());
            request.setRequestProperty("Accept-Encoding",
                nuget ? "gzip" : "identity");
            request.setRequestProperty("User-Agent", "SSPKS-Worker/1");
            status = request.getResponseCode();
            if (status != 200) result = failure(status);
            else if (request.getContentLengthLong() > LIMIT) result =
                "样本超过 4 MiB";
            else {
                byte[] bytes = read(request, deadline, nuget);
                if (bytes.length > LIMIT) result = "样本超过 4 MiB";
                else return new Transfer(sample.path(), status, bytes, null);
            }
        } catch (SocketTimeoutException failure) {
            result = "下载超时";
        } catch (SSLException failure) {
            result = "TLS 校验失败";
        } catch (UnknownHostException failure) {
            result = "无法解析仓库或代理域名";
        } catch (IOException failure) {
            result = "连接或文件读取失败";
        } finally {
            if (request != null) request.disconnect();
        }
        return new Transfer(sample.path(), status, null, result);
    }

    private static byte[] read(HttpsURLConnection request,
        long deadline,
        boolean nuget) throws IOException {
        String encoding = request.getContentEncoding();
        boolean gzip = nuget && "gzip".equalsIgnoreCase(encoding);
        if (!gzip && encoding != null && !"identity".equalsIgnoreCase(encoding)) throw new IOException();
        // 同时限制线上传输量和解压后的大小，避免跳过长度或超时检查。
        byte[] bytes;
        try (InputStream input = request.getInputStream()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            while (buffer.size() <= LIMIT) {
                remaining(deadline);
                int count = input.read(chunk,
                    0,
                    Math.min(chunk.length, LIMIT + 1 - buffer.size()));
                if (count < 0) break;
                buffer.write(chunk, 0, count);
            }
            bytes = buffer.toByteArray();
        }
        if (bytes.length > LIMIT) return bytes;
        if (request.getContentLengthLong() >= 0 &&
            bytes.length != request.getContentLengthLong()) throw new IOException();
        if (!gzip) return bytes;
        try (GZIPInputStream decoded = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return decoded.readNBytes(LIMIT + 1);
        }
    }

    private static String failure(int status) {
        if (status >= 300 && status < 400) return "返回跳转，未跟随";
        if (status == 401 || status == 403 || status == 407) return "访问被拒绝，请核对授权";
        if (status == 404) return "没有该样本，请核对路径或覆盖范围";
        if (status == 429) return "请求受限";
        return "仓库未返回有效文件";
    }
}

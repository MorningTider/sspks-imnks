package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.dto.DependencySources.Repository;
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

    /**
     * 测试已登记来源中的固定样本。按下载或元数据策略分别选择代理。
     *
     * @param source 当前已授权的依赖源
     * @param proxyId 已批准代理标识、直连或继承选项
     * @return 文件摘要或元数据固定记录的核验结果
     */
    public Report verify(Repository source, String proxyId) {
        long start = System.nanoTime();
        DependencySamples sample = DependencySamples.select(source.ecosystem());
        if (source.credential()) return new Report(false,
            "需由 Worker 使用私仓凭据验证，平台未发起请求",
            null,
            0,
            0,
            null,
            sample.path());
        Proxy proxy = network.dependencyProbeProxy(source.ecosystem().startsWith("tool-"),
            proxyId);
        HttpsURLConnection request = null;
        String result;
        Integer status = null;
        String digest = null;
        boolean ok = false;
        int size = 0;
        try {
            request = open(URI.create(source.base() + sample.path()), proxy);
            request.setConnectTimeout(4000);
            request.setReadTimeout(6000);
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
                byte[] bytes = read(request, start, nuget);
                size = bytes.length;
                if (size > LIMIT) result = "样本超过 4 MiB";
                else {
                    digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    ok = sample.matches(source.ecosystem(), bytes, digest);
                    result = ok
                        ? sample.expected() == null
                            ? "版本记录核验通过"
                            : "文件摘要核验通过"
                        : "内容与预期不符，检查镜像路径和同步状态";
                }
            }
        } catch (SocketTimeoutException failure) {
            result = "下载超时";
        } catch (SSLException failure) {
            result = "TLS 校验失败";
        } catch (UnknownHostException failure) {
            result = "无法解析仓库或代理域名";
        } catch (IOException failure) {
            result = "连接或文件读取失败";
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            if (request != null) request.disconnect();
        }
        return new Report(ok,
            result,
            status,
            size,
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
            digest,
            sample.path());
    }

    private static byte[] read(HttpsURLConnection request,
        long start,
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
                if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(15)) throw new SocketTimeoutException();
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

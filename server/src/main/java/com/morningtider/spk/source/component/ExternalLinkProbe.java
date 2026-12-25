package com.morningtider.spk.source.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.exception.ExternalSourceException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * 仅访问白名单中的公开直连地址。摘要在内存中流式计算，下载内容不落盘、不入库。
 */
@Component
public class ExternalLinkProbe {

    private static final int MAX_SAMPLE = 1024 * 1024;
    private static final long SAMPLE_TIMEOUT = Duration.ofSeconds(6).toNanos();
    private static final long FULL_TIMEOUT = Duration.ofSeconds(45).toNanos();

    @Resource
    private ExternalCatalogClient client;

    /**
     * 单项下载的诊断和已读取的正文总量，包含失败请求和溢出检测字节。
     */
    public record Result(String reason, long bytes) {}

    /**
     * 抽样巡检。大文件仅核对 HEAD，不将响应头检查视为已通过摘要验证。
     *
     * @param item 已经过公开目录解析和来源规则过滤的选择
     * @return 固定诊断类型，不含链接或上游响应
     */
    public String inspect(DsmExternalPackageVo item) {
        return probe(item, false, Long.MAX_VALUE, SAMPLE_TIMEOUT).reason();
    }

    /**
     * 强制完整 GET 并核对目录声明，预算不足时不发起请求。
     *
     * @param item 已准入的公开候选
     * @param available 本次剩余可读字节
     * @param remainingNanos 本次剩余执行时间，纳秒
     * @return 校验结果与实际读取的正文长度
     */
    public Result verify(DsmExternalPackageVo item,
        long available,
        long remainingNanos) {
        return probe(item,
            true,
            available,
            Math.min(remainingNanos, FULL_TIMEOUT));
    }

    private Result probe(DsmExternalPackageVo item,
        boolean full,
        long available,
        long duration) {
        long start = System.nanoTime();
        JsonNode entry = item.original();
        long size = entry.path("size").asLong();
        URI link = URI.create(entry.path("link").asText());
        if (PublicFeedParser.privateLink(link) || size <= 0) return new Result("BLOCKED",
            0);
        if (full && (available < size || duration <= 0)) return new Result("DEFERRED",
            0);
        try {
            client.validatePackageUri(link);
        } catch (ExternalSourceException denied) {
            return new Result("BLOCKED", 0);
        }
        try {
            HttpURLConnection connection = client.connect(link,
                "application/octet-stream");
            try {
                int millis = (int) Math.clamp(TimeUnit.NANOSECONDS.toMillis(duration),
                    1,
                    2500);
                connection.setConnectTimeout(millis);
                connection.setReadTimeout(millis);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Connection", "close");
                boolean head = !full && size > MAX_SAMPLE;
                connection.setRequestMethod(head ? "HEAD" : "GET");
                int status = connection.getResponseCode();
                if (status == 429) return new Result("LIMITED", 0);
                if (status != HttpURLConnection.HTTP_OK) return new Result("UNAVAILABLE",
                    0);
                String type = connection.getContentType();
                if (type != null &&
                    type.toLowerCase(Locale.ROOT).startsWith("text/html")) return new Result("UNAVAILABLE", 0);
                long length = connection.getContentLengthLong();
                if (length >= 0 && length != size) return new Result("SIZE", 0);
                if (head) return new Result(length < 0 ? "HEAD_ONLY" : "HEAD_SIZE",
                    0);
                // 无长度响应必须留一个字节区分恰好读完与超长正文，不能超预算探测。
                if (length < 0 && available == size) return new Result("NEEDS_MARGIN",
                    0);
                String md5 = entry.path("md5").asText("");
                return digest(connection,
                    start,
                    duration,
                    size,
                    available,
                    md5.isBlank() ? entry.path("checksum").asText() : md5);
            } finally {
                connection.disconnect();
            }
        } catch (SocketTimeoutException error) {
            return new Result("TIMEOUT", 0);
        } catch (IOException | ExternalSourceException error) {
            return new Result("UNAVAILABLE", 0);
        }
    }

    private Result digest(HttpURLConnection connection,
        long start,
        long duration,
        long expected,
        long available,
        String md5) {
        long received = 0;
        try (InputStream stream = connection.getInputStream()) {
            MessageDigest sum = MessageDigest.getInstance("MD5");
            byte[] bytes = new byte[32768];
            while (received <= expected && received < available) {
                if (Thread.currentThread().isInterrupted() ||
                    System.nanoTime() - start >= duration) return new Result("TIMEOUT", received);
                int read = stream.read(bytes,
                    0,
                    (int) Math.min(bytes.length,
                        Math.min(available - received, expected - received + 1)));
                if (read < 0) break;
                sum.update(bytes, 0, read);
                received += read;
            }
            if (System.nanoTime() - start >= duration) return new Result("TIMEOUT",
                received);
            if (received != expected) return new Result("SIZE", received);
            return new Result(HexFormat.of().formatHex(sum.digest()).equalsIgnoreCase(md5)
                    ? "VERIFIED"
                    : "DIGEST",
                received);
        } catch (SocketTimeoutException error) {
            return new Result("TIMEOUT", received);
        } catch (IOException error) {
            return new Result("UNAVAILABLE", received);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("无法校验第三方目录声明的 MD5",
                error);
        }
    }
}

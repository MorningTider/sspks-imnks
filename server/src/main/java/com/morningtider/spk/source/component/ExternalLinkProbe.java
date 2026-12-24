package com.morningtider.spk.source.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.exception.ExternalSourceException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 对公开目录中已通过准入的单项做限量复测。无跨站跳转、身份凭证、自动重试或制品落盘。
 */
@Component
public class ExternalLinkProbe {

    private static final int MAX_BYTES = 1024 * 1024;
    private static final long TIMEOUT = Duration.ofSeconds(6).toNanos();

    @Resource
    private ExternalCatalogClient client;

    /**
     * 复用显式下载主机白名单。大文件仅核对 HEAD，不将响应头检查视为已通过摘要验证。
     *
     * @param item 已经过公开目录解析和来源规则过滤的选择
     * @return 固定诊断类型，不包含原始链接或上游响应
     */
    public String inspect(DsmExternalPackageVo item) {
        JsonNode entry = item.original();
        long size = entry.path("size").asLong();
        URI link = URI.create(entry.path("link").asText());
        if (PublicFeedParser.privateLink(link) || size <= 0) return "BLOCKED";
        try {
            client.validatePackageUri(link);
        } catch (ExternalSourceException denied) {
            return "BLOCKED";
        }
        try {
            HttpURLConnection connection = client.connect(link,
                "application/octet-stream");
            try {
                connection.setConnectTimeout(2500);
                connection.setReadTimeout(2500);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Connection", "close");
                boolean head = size > MAX_BYTES;
                connection.setRequestMethod(head ? "HEAD" : "GET");
                long start = System.nanoTime();
                int status = connection.getResponseCode();
                if (status == 429) return "LIMITED";
                if (status != HttpURLConnection.HTTP_OK) return "UNAVAILABLE";
                String type = connection.getContentType();
                if (type != null &&
                    type.toLowerCase(Locale.ROOT).startsWith("text/html")) return "UNAVAILABLE";
                long length = connection.getContentLengthLong();
                if (length >= 0 && length != size) return "SIZE";
                if (head) return length < 0 ? "HEAD_ONLY" : "HEAD_SIZE";
                String md5 = entry.path("md5").asText("");
                return digest(connection,
                    start,
                    size,
                    md5.isBlank() ? entry.path("checksum").asText() : md5);
            } finally {
                connection.disconnect();
            }
        } catch (IOException | ExternalSourceException error) {
            return "UNAVAILABLE";
        }
    }

    private String digest(HttpURLConnection connection,
        long start,
        long expected,
        String md5) throws IOException {
        try (InputStream stream = connection.getInputStream()) {
            MessageDigest sum = MessageDigest.getInstance("MD5");
            byte[] bytes = new byte[8192];
            long received = 0;
            while (received <= expected) {
                int read = stream.read(bytes,
                    0,
                    (int) Math.min(bytes.length, expected - received + 1));
                if (System.nanoTime() - start > TIMEOUT) return "UNAVAILABLE";
                if (read < 0) break;
                sum.update(bytes, 0, read);
                received += read;
            }
            if (received != expected) return "SIZE";
            return HexFormat.of().formatHex(sum.digest()).equalsIgnoreCase(md5)
                ? "VERIFIED"
                : "DIGEST";
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("无法校验第三方目录声明的 MD5",
                error);
        }
    }
}

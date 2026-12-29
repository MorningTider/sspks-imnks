package com.morningtider.spk.source.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.morningtider.spk.source.component.ExternalCatalogClient.Route;
import com.morningtider.spk.source.component.SynologyCatalog.File;
import com.morningtider.spk.source.component.SynologyCatalog.Profile;
import java.io.EOFException;
import java.io.IOException;
import java.io.Serial;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;

/** 单次分析的只读请求。目录与所有文件共享同一出口、时间预算和下载检查次数。 */
final class SynologyProbe {

    private static final int MAX_SECONDS = 15;
    private static final int MAX_HEADS = 8;
    private final ExternalCatalogClient client;
    private final Route route;
    private final long deadline;
    private int heads;

    SynologyProbe(ExternalCatalogClient client, Route route) {
        this.client = client;
        this.route = route;
        deadline =
            System.nanoTime() +
            TimeUnit.SECONDS.toNanos(Math.min(MAX_SECONDS, route.catalogSeconds()));
    }

    byte[] directory(Profile profile) throws IOException {
        URI uri = URI.create("https://www.synology.com/api/support/findDownloadInfo?lang=en-us&product=" +
                URLEncoder.encode(profile.product(), StandardCharsets.UTF_8) +
                "&major=" +
                profile.major() +
                "&minor=" +
                profile.minor());
        return request(uri, false, connection -> {
            long length = connection.getContentLengthLong();
            byte[] data = ExternalCatalogClient.catalogBody(connection,
                deadline);
            if (length >= 0 && data.length != length) throw new EOFException();
            return data;
        });
    }

    boolean available(File file) throws IOException {
        return request(file.url(), true, connection -> {
            long size = connection.getContentLengthLong();
            String type = connection.getContentType();
            return (size > 0 &&
                size <= 1024L * 1024 * 1024 &&
                type != null &&
                "application/octet-stream".equalsIgnoreCase(type.split(";", 2)[0].strip()));
        });
    }

    private interface Response<T> {
        T read(HttpURLConnection connection) throws IOException;
    }

    private <T> T request(URI uri,
        boolean head,
        Response<T> response) throws IOException {
        for (int attempt = 1; ; attempt++) {
            int remaining = remainingMillis();
            if (head && heads >= MAX_HEADS) throw new ProbeLimit();
            if (head) heads++;
            // 首次请求为重试预留时间，第二次只用剩余额度。每次都重新建连。
            int timeout = attempt == 1 ? Math.max(1, remaining / 2) : remaining;
            HttpURLConnection connection = client.connect(uri,
                head ? "application/octet-stream" : "application/json",
                route.proxy());
            try {
                connection.setConnectTimeout(timeout);
                connection.setReadTimeout(timeout);
                if (head) {
                    connection.setRequestMethod("HEAD");
                    connection.setRequestProperty("Accept-Encoding",
                        "identity");
                }
                int status = connection.getResponseCode();
                remainingMillis();
                if (status != HttpURLConnection.HTTP_OK) {
                    if (attempt == 1 &&
                        !Thread.currentThread().isInterrupted() &&
                        transientStatus(status) &&
                        connection.getHeaderField("Retry-After") == null) continue;
                    throw new HttpFailure(status);
                }
                T result = response.read(connection);
                remainingMillis();
                return result;
            } catch (SocketTimeoutException
                | SocketException
                | EOFException temporary) {
                if (attempt != 1 || Thread.currentThread().isInterrupted()) throw temporary;
            } finally {
                connection.disconnect();
            }
        }
    }

    private int remainingMillis() throws SocketTimeoutException {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new SocketTimeoutException();
        return Math.max(1, (int) TimeUnit.NANOSECONDS.toMillis(left));
    }

    private boolean transientStatus(int status) {
        return status == 408 || status == 502 || status == 503 || status == 504;
    }

    private static final class HttpFailure extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        private final int status;

        HttpFailure(int status) {
            this.status = status;
        }
    }

    private static final class ProbeLimit extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;
    }

    /** 只返回固定诊断及状态码，不回显异常、代理地址或目录正文。 */
    static String problem(String phase, IOException failure) {
        return (phase +
            switch (failure) {
                case SocketTimeoutException timeout -> "超时，请检查平台的外部套件源出口和目录时限";
                case UnknownHostException dns -> "域名解析失败，请检查平台 DNS 和代理";
                case SSLException tls -> "TLS 校验失败，请检查平台时间和证书信任";
                case JsonProcessingException invalid -> "响应格式不正确，请核对目录服务";
                case ProbeLimit limit -> "已达到本次下载检查次数上限";
                case HttpFailure http -> http.status == 429
                    ? "请求受限（HTTP 429），请稍后重试"
                    : "返回 HTTP " + http.status + "，未能核实依赖";
                default -> "连接或读取失败，请检查平台网络和代理";
            });
    }
}

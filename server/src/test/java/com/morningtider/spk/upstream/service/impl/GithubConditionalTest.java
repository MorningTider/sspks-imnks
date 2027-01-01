package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

class GithubConditionalTest {

    private static final String SHA = "a".repeat(40);
    private static final String REPOSITORY =
        "https://github.com/example/releases";

    private byte[] gzip(String input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream stream = new GZIPOutputStream(out)) {
            stream.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @ParameterizedTest
    @CsvSource({
        "W/\"v1\",W/\"v1\"",
        "W/\"v1\",\"v1\"",
        "\"v1\",W/\"v1\"",
        "W/\"v1\",''",
    })
    void secondPreviewRevalidatesGzippedPagesAndRef(String etag,
        String validator) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0),
            0);
        List<String> callbacks = new CopyOnWriteArrayList<>();
        server.createContext("/", exchange -> {
            try (exchange) {
                String conditional = exchange
                    .getRequestHeaders()
                    .getFirst("If-None-Match");
                boolean page = exchange
                    .getRequestURI()
                    .getPath()
                    .endsWith("/releases");
                callbacks.add((page ? "page" : "ref") + String.valueOf(conditional));
                if (conditional != null) {
                    if (!validator.isEmpty()) exchange
                        .getResponseHeaders()
                        .set("ETag", validator);
                    exchange.sendResponseHeaders(304, -1);
                    return;
                }
                byte[] payload = gzip(page
                        ? "[{\"tag_name\":\"pkg-v1.0\"}]"
                        : "{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                              SHA +
                              "\"}}");
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                exchange.getResponseHeaders().set("ETag", etag);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            GithubUpstreamVersionService service =
                new GithubUpstreamVersionService();
            RestClient client = service
                .clientFor(Proxy.NO_PROXY, 5)
                .mutate()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .build();
            ReflectionTestUtils.setField(service, "client", client);
            assertEquals(SHA,
                service.preview(REPOSITORY, "RELEASE", "pkg-", "").commitSha());
            assertEquals(SHA,
                service.preview(REPOSITORY, "RELEASE", "pkg-", "").commitSha());
            assertEquals(List.of("pagenull", "refnull", "page" + etag, "ref" + etag),
                callbacks);
        } finally {
            server.stop(0);
        }
    }
}

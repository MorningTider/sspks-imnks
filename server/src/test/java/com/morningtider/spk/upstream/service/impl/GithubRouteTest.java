package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GithubRouteTest {

    private static final String REPO = "https://github.com/example/team";
    private static final String API =
        "https://api.github.com/repos/example/team";
    private static final String FIRST = API + "/releases?per_page=100&page=1";
    private static final String SECOND = API + "/releases?per_page=100&page=2";
    private static final String REF = API + "/git/ref/heads/main";
    private static final Proxy BACKUP = new Proxy(Proxy.Type.HTTP,
        InetSocketAddress.createUnresolved("backup.example", 8080));
    private static final String SHA = "a".repeat(40);
    private static final String COMMIT =
        "{\"object\":{\"type\":\"commit\",\"sha\":\"" + SHA + "\"}}";
    private final GithubUpstreamVersionService github =
        new GithubUpstreamVersionService();
    private MockRestServiceServer upstream;

    @BeforeEach
    void create() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        upstream = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(github, "client", builder.build());
    }

    private byte[] gzip(String input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test
    void compressedMetadataAndTagResponses() throws Exception {
        upstream
            .expect(requestTo(FIRST))
            .andExpect(header("Accept-Encoding", "gzip"))
            .andRespond(withSuccess(gzip("[{\"tag_name\":\"pkg-v1.0\"}]"),
                    MediaType.APPLICATION_JSON).header("Content-Encoding", "gzip"));
        upstream
            .expect(requestTo(API + "/git/ref/tags/pkg-v1.0"))
            .andRespond(withSuccess(gzip(COMMIT), MediaType.APPLICATION_JSON).header("Content-Encoding",
                    "gzip"));
        assertEquals(SHA,
            github.preview(REPO, "RELEASE", "pkg-", "").commitSha());
        upstream.verify();
    }

    @Test
    void midBodyCloseQualifiesForSchedulerBackoffWithoutReplayingTheRequest() {
        upstream.expect(requestTo(FIRST)).andRespond(request ->
            new MockClientHttpResponse(new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("closed");
                    }
                },
                HttpStatus.OK));
        UpstreamTransientException failure = assertThrows(UpstreamTransientException.class,
            () ->
                GithubRequests.scheduled(() ->
                    github.preview(REPO, "RELEASE", "pkg-", "")));
        assertEquals("GitHub 发行记录", failure.getPhase());
        upstream.verify();
    }

    @Test
    void cachedFirstPageDoesNotMaskChangedLaterReleasesAndFullLastPageEndsTheScan() throws Exception {
        String first = page("pkg-v2.0");
        upstream
            .expect(requestTo(FIRST))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess(gzip(first), MediaType.APPLICATION_JSON)
                    .header("Content-Encoding", "gzip")
                    .header("ETag", "\"one\"")
                    .header("Link",
                        "<https://untrusted.example/fake>; rel=\"next\""));
        upstream
            .expect(requestTo(SECOND))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess(gzip(page("pkg-v1.0")), MediaType.APPLICATION_JSON)
                    .header("Content-Encoding", "gzip")
                    .header("ETag", "\"two\"")
                    .header("Link",
                        "<https://api.github.com/previous>; rel=\"prev\""));
        upstream
            .expect(requestTo(API + "/git/ref/tags/pkg-v2.0"))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(FIRST))
            .andExpect(header("If-None-Match", "\"one\""))
            .andRespond(withStatus(HttpStatus.NOT_MODIFIED));
        upstream
            .expect(requestTo(SECOND))
            .andExpect(header("If-None-Match", "\"two\""))
            .andRespond(withSuccess("[{\"tag_name\":\"pkg-v5.0\"}]",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/pkg-v5.0"))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON));
        assertEquals("pkg-v2.0",
            github.preview(REPO, "RELEASE", "pkg-", "").ref());
        assertEquals("pkg-v5.0",
            github.preview(REPO, "RELEASE", "pkg-", "").ref());
        upstream.verify();
    }

    private String page(String first) {
        return ("[{\"tag_name\":\"" +
            first +
            "\"}" +
            ",{\"tag_name\":\"unrelated-1.0\"}".repeat(99) +
            "]");
    }

    @Test
    void unchangedFullPageWithoutLinkCannotHideANewThirdPage() throws Exception {
        for (int pass = 0; pass < 2; pass++) {
            upstream
                .expect(requestTo(FIRST))
                .andRespond(withSuccess(page("pkg-v3.0"), MediaType.APPLICATION_JSON));
            if (pass == 0) {
                upstream
                    .expect(requestTo(SECOND))
                    .andRespond(withSuccess(page("pkg-v1.0"),
                            MediaType.APPLICATION_JSON)
                            .header("ETag", "\"second\"")
                            .header("Link",
                                "<https://api.github.com/previous>; rel=\"prev\""));
            } else {
                upstream
                    .expect(requestTo(SECOND))
                    .andExpect(header("If-None-Match", "\"second\""))
                    .andRespond(withStatus(HttpStatus.NOT_MODIFIED));
                upstream
                    .expect(requestTo(API + "/releases?per_page=100&page=3"))
                    .andRespond(withSuccess("[{\"tag_name\":\"pkg-v6.0\"}]",
                            MediaType.APPLICATION_JSON));
            }
            String tag = pass == 0 ? "pkg-v3.0" : "pkg-v6.0";
            upstream
                .expect(requestTo(API + "/git/ref/tags/" + tag))
                .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON));
        }
        assertEquals("pkg-v3.0",
            github.preview(REPO, "RELEASE", "pkg-", "").ref());
        assertEquals("pkg-v6.0",
            github.preview(REPO, "RELEASE", "pkg-", "").ref());
        upstream.verify();
    }

    @Test
    void aLastPageFailureCannotPublishAPartialHighestRelease() {
        upstream
            .expect(requestTo(FIRST))
            .andRespond(withSuccess("[{\"tag_name\":\"pkg-v1.0\"}]",
                    MediaType.APPLICATION_JSON).header("Link",
                    "<https://another.example/arbitrary>; rel=\"next\""));
        upstream
            .expect(requestTo(SECOND))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        assertThrows(UpstreamTransientException.class, () ->
            GithubRequests.scheduled(() ->
                github.preview(REPO, "RELEASE", "pkg-", "")));
        upstream.verify();
    }

    @Test
    void truncatedTransportIsTemporaryButInvalidEncodingChecksumOrOversizeStops() throws Exception {
        byte[] compressed = gzip(COMMIT);
        byte[] truncated = Arrays.copyOf(compressed, compressed.length - 1);
        compressed[compressed.length - 2] ^= 1;
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(truncated, MediaType.APPLICATION_JSON).header("Content-Encoding",
                    "gzip"));
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(compressed, MediaType.APPLICATION_JSON).header("Content-Encoding",
                    "gzip"));
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON).header("Content-Encoding",
                    "br"));
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON).header("Content-Length",
                    Integer.toString(COMMIT.length() + 1)));
        assertThrows(UpstreamTransientException.class, () ->
            GithubRequests.scheduled(() ->
                github.preview(REPO, "BRANCH", "main", "")));
        for (int i = 0; i < 2; i++) {
            UpstreamException error = assertThrows(UpstreamException.class,
                () -> github.preview(REPO, "BRANCH", "main", ""));
            assertFalse(error instanceof UpstreamTransientException);
        }
        assertThrows(UpstreamTransientException.class, () ->
            GithubRequests.scheduled(() ->
                github.preview(REPO, "BRANCH", "main", "")));
        upstream.verify();
        GithubBody oversized = new GithubBody(gzip("x".repeat(513)), true);
        assertThrows(UpstreamException.class, () -> oversized.decoded(512));
    }

    @Test
    void conditionalResponseMustMatchPreviouslyRequestedEtag() {
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON).header("ETag",
                    "\"one\""));
        upstream
            .expect(requestTo(REF))
            .andExpect(header("If-None-Match", "\"one\""))
            .andRespond(withStatus(HttpStatus.NOT_MODIFIED).header("ETag", "\"two\""));
        assertEquals(SHA,
            github.preview(REPO, "BRANCH", "main", "").commitSha());
        assertThrows(UpstreamException.class, () ->
            github.preview(REPO, "BRANCH", "main", ""));
        upstream.verify();
    }

    @Test
    void certificateFailuresAndRateLimitsDoNotRotateRoutes() throws Exception {
        GithubRequests requests = new GithubRequests();
        List<Proxy> ordered = List.of(Proxy.NO_PROXY, BACKUP);
        List<Proxy> visited = new ArrayList<>();
        for (UpstreamException issue : List.of(GithubRequests.bodyFailure(new SSLHandshakeException("certificate")),
            new UpstreamTransientException(UpstreamErrorCode.UPSTREAM_RATE_LIMITED,
                null),
            new UpstreamTransientException(UpstreamErrorCode.GITHUB_TEMPORARY,
                Instant.MAX))) {
            visited.clear();
            assertSame(issue,
                assertThrows(UpstreamException.class, () ->
                    requests.read(ordered, route -> {
                        visited.add(route);
                        throw issue;
                    })));
            assertEquals(List.of(Proxy.NO_PROXY), visited);
        }
        upstream
            .expect(requestTo(REF))
            .andRespond(withStatus(HttpStatus.FORBIDDEN)
                    .body(gzip("{\"message\":\"secondary rate limit\"}"))
                    .header("Content-Encoding", "gzip"));
        UpstreamTransientException limit = assertThrows(UpstreamTransientException.class,
            () -> github.preview(REPO, "BRANCH", "main", ""));
        assertEquals(UpstreamErrorCode.UPSTREAM_RATE_LIMITED.getCode(),
            limit.getErrorCode());
        upstream.verify();
    }

    @Test
    void switchesOnlyFailedRequestInOrderWithIndependentCachesAndHonorsRouteChanges() {
        Proxy third = new Proxy(Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved("third.example", 8080));
        class Routes extends NetworkRoutes {

            List<Proxy> current = List.of(Proxy.NO_PROXY, BACKUP, third);
            int seconds = 13;

            @Override
            public List<Proxy> githubRoutes() {
                return current;
            }

            @Override
            public int githubTimeoutSeconds() {
                return seconds;
            }
        }
        Routes routes = new Routes();
        List<Proxy> visited = new ArrayList<>();
        RestClient direct = (RestClient) ReflectionTestUtils.getField(github,
            "client");
        GithubUpstreamVersionService service =
            new GithubUpstreamVersionService() {
                @Override
                RestClient clientFor(Proxy route, int seconds) {
                    visited.add(route);
                    assertEquals(routes.seconds, seconds);
                    return direct;
                }
            };
        ReflectionTestUtils.setField(service, "networkRoutes", routes);
        upstream
            .expect(requestTo(REF))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON).header("ETag",
                    "\"main\""));
        upstream
            .expect(requestTo(REF))
            .andExpect(header("If-None-Match", "\"main\""))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        upstream
            .expect(requestTo(REF))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess("{\"object\":", MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(REF))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess(COMMIT, MediaType.APPLICATION_JSON).header("ETag",
                    "\"third\""));
        upstream
            .expect(requestTo(REF))
            .andExpect(header("If-None-Match", "\"third\""))
            .andRespond(withStatus(HttpStatus.NOT_MODIFIED));
        assertEquals(SHA,
            service.preview(REPO, "BRANCH", "main", "").commitSha());
        assertEquals(SHA,
            GithubRequests.scheduled(() ->
                service.preview(REPO, "BRANCH", "main", "")).commitSha());
        routes.current = List.of(third);
        routes.seconds = 16;
        assertEquals(SHA,
            service.preview(REPO, "BRANCH", "main", "").commitSha());
        assertEquals(List.of(Proxy.NO_PROXY, Proxy.NO_PROXY, BACKUP, third, third),
            visited);
        assertSame(github.clientFor(BACKUP, 16), github.clientFor(BACKUP, 16));
        assertNotSame(github.clientFor(BACKUP, 13),
            github.clientFor(BACKUP, 16));
        upstream.verify();
    }

    @Test
    void actualJdkBodyDeadlineReleasesTheSchedulerForAutomaticRetry() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0),
            0);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch received = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, COMMIT.length());
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                received.countDown();
                interrupted.await(6, TimeUnit.SECONDS);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            RestClient local = github
                .clientFor(Proxy.NO_PROXY, 1)
                .mutate()
                .baseUrl(origin)
                .build();
            ReflectionTestUtils.setField(github, "client", local);
            long started = System.nanoTime();
            assertThrows(UpstreamTransientException.class, () ->
                GithubRequests.scheduled(() ->
                    github.preview(REPO, "BRANCH", "main", "")));
            assertEquals(0, received.getCount());
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5));
        } finally {
            interrupted.countDown();
            server.stop(0);
        }
    }
}

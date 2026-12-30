package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GithubSourceFileTest {

    private static final String REPOSITORY =
        "https://github.com/example/demo.git";
    private static final String ENDPOINT =
        "https://api.github.com/repos/example/demo/git/";
    private static final String COMMIT = "1".repeat(40);
    private static final String TREE = "2".repeat(40);
    private static final String BLOB =
        "62175c5c9e90279603b8216831cfda938af45014";

    private final GithubUpstreamVersionService github =
        new GithubUpstreamVersionService();
    private MockRestServiceServer server;

    @BeforeEach
    void bindClient() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.github.com");
        server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(github, "client", builder.build());
    }

    @Test
    void readsNestedRegularFileFromThePinnedCommit() {
        HttpsGitVersionLookup lookup = new HttpsGitVersionLookup();
        ReflectionTestUtils.setField(lookup, "github", github);
        ReflectionTestUtils.setField(lookup,
            "allowedOrigins",
            "https://github.com");
        ReflectionTestUtils.setField(lookup, "httpsProxy", "");
        ReflectionTestUtils.setField(lookup, "caFile", "");
        tree(COMMIT, "backend", "040000", "tree", TREE);
        tree(TREE, "uv.lock", "100644", "blob", BLOB);
        blob("fixed source\n");

        assertArrayEquals("fixed source\n".getBytes(StandardCharsets.UTF_8),
            lookup.sourceFile(REPOSITORY, COMMIT, "backend/uv.lock", null));
        server.verify();
    }

    @Test
    void rejectsLinksAndUnverifiedBlobContent() {
        tree(COMMIT, "uv.lock", "120000", "blob", BLOB);
        tree(COMMIT, "uv.lock", "100644", "blob", BLOB);
        blob("stale source\n");

        for (int index = 0; index < 2; index++) {
            UpstreamException exception = assertThrows(UpstreamException.class,
                () -> github.trySourceFile(REPOSITORY, COMMIT, "uv.lock"));
            assertEquals(UpstreamErrorCode.WORKFLOW_SOURCE_FILE.getCode(),
                exception.getErrorCode());
        }
        server.verify();
    }

    @Test
    void leavesUnavailableApiAndOtherOriginsToTheGitTransport() {
        server
            .expect(ExpectedCount.twice(),
                requestTo(ENDPOINT + "trees/" + COMMIT))
            .andRespond(withServiceUnavailable());

        assertTrue(github.trySourceFile(REPOSITORY, COMMIT, "uv.lock").isEmpty());
        assertTrue(github
                .trySourceFile("https://git.example.com/example/demo",
                    COMMIT,
                    "uv.lock")
                .isEmpty());
        server.verify();
    }

    private void tree(String id,
        String name,
        String mode,
        String type,
        String sha) {
        server.expect(requestTo(ENDPOINT + "trees/" + id)).andRespond(withSuccess("""
                {"tree":[{"path":"%s","mode":"%s","type":"%s","sha":"%s","size":13}],"truncated":false}
                """.formatted(name, mode, type, sha),
                MediaType.APPLICATION_JSON));
    }

    private void blob(String bytes) {
        server
            .expect(requestTo(ENDPOINT + "blobs/" + BLOB))
            .andExpect(header(HttpHeaders.ACCEPT, "application/vnd.github.raw+json"))
            .andRespond(withSuccess(bytes, MediaType.APPLICATION_OCTET_STREAM));
    }
}

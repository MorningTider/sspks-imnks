package com.morningtider.spk.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withTooManyRequests;

import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamTransientException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.impl.GithubUpstreamVersionService;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GithubUpstreamVersionServiceTest {

    private static final String REPO = "https://github.com/example/demo";
    private static final String API =
        "https://api.github.com/repos/example/demo";
    private static final String SHA =
        "0123456789abcdef0123456789abcdef01234567";

    private GithubUpstreamVersionService service;
    private MockRestServiceServer upstream;

    @BeforeEach
    void setUp() {
        RestClient.Builder client = RestClient.builder().baseUrl("https://api.github.com");
        upstream = MockRestServiceServer.bindTo(client).build();
        service = new GithubUpstreamVersionService();
        ReflectionTestUtils.setField(service, "client", client.build());
    }

    @Test
    void previewUsesTheActualGithubDefaultBranchWithoutPersistingADynamicReference() {
        upstream
            .expect(requestTo(API))
            .andRespond(withSuccess("{\"default_branch\":\"trunk\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/heads/trunk"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));
        assertEquals(new UpstreamCandidateDto("BRANCH", "trunk", SHA),
            service.preview(REPO, "DEFAULT_BRANCH", "", ""));
        assertThrows(ServiceException.class, () ->
            service.validate(REPO, "DEFAULT_BRANCH", "", ""));
        upstream.verify();
    }

    @Test
    void usesProjectIdentityForReleaseAndTagResolutionWithoutChangingDefault() {
        PlatformSettingsService settings = mock(PlatformSettingsService.class,
            RETURNS_DEEP_STUBS);
        GitCredentialService credentials = mock(GitCredentialService.class);
        when(settings.automation().services().githubCredentialId()).thenReturn("platform");
        when(credentials.resolveGithubApi("platform")).thenReturn(new GitRepositoryAccessDto("user", "default-token"));
        when(credentials.resolveGithubApi("project")).thenReturn(new GitRepositoryAccessDto("user", "project-token"));
        ReflectionTestUtils.setField(service, "settings", settings);
        ReflectionTestUtils.setField(service, "credentials", credentials);
        String assetUrl = REPO + "/releases/download/v1/demo.spk";
        upstream
            .expect(requestTo(API + "/releases/tags/v1"))
            .andExpect(header("Authorization", "Bearer project-token"))
            .andRespond(withSuccess("""
                    {"tag_name":"v1","prerelease":false,"draft":false,
                    "assets":[{"name":"demo.spk","size":123,"state":"uploaded","digest":"sha256:%s","browser_download_url":"%s"}]}
                    """.formatted("a".repeat(64), assetUrl),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v1"))
            .andExpect(header("Authorization", "Bearer project-token"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON).header("ETag", "project"));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v1"))
            .andExpect(header("Authorization", "Bearer default-token"))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));
        UpstreamCandidateDto release = service.stableRelease(REPO,
            "v1",
            SHA,
            "project");
        assertEquals("demo.spk", release.assets().getFirst().name());
        assertEquals(SHA, service.preview(REPO, "TAG", "v1", "").commitSha());
        upstream.verify();
    }

    @Test
    void distinguishesFastForwardFromRewrittenAndUnavailableHistory() {
        String next = "a".repeat(40);
        String compare = API + "/compare/" + SHA + "..." + next + "?per_page=1";
        upstream
            .expect(requestTo(compare))
            .andRespond(withSuccess("{\"status\":\"ahead\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(compare))
            .andRespond(withSuccess("{\"status\":\"diverged\"}",
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(compare))
            .andRespond(withSuccess("{\"status\":\"behind\"}",
                    MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(compare)).andRespond(withResourceNotFound());
        assertTrue(service.isFastForward(REPO, SHA, next));
        assertFalse(service.isFastForward(REPO, SHA, next));
        assertFalse(service.isFastForward(REPO, SHA, next));
        assertThrows(ServiceException.class, () ->
            service.isFastForward(REPO, SHA, next));
        upstream.verify();
    }

    @Test
    void resolvesReleaseTagToAnImmutableCommit() {
        upstream.expect(requestTo(API + "/releases/latest")).andRespond(withSuccess("""
                {"tag_name":"v1.0.0","assets":[
                  {"id":123,"name":"demo.spk","size":1024,"digest":"sha256:demo","browser_download_url":"https://github.com/example/demo/releases/download/v1.0.0/demo.spk"},
                  {"name":"untrusted.spk","size":1024,"browser_download_url":"https://github.com.example.net/demo.spk"}
                ]}
                """,
                MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v1.0.0"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        SHA +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        UpstreamCandidateDto release = service.preview(REPO, "RELEASE", "", "");
        assertEquals(SHA, release.commitSha());
        assertEquals(List.of(new UpstreamAssetDto("demo.spk",
                    1024,
                    "sha256:demo",
                    "https://github.com/example/demo/releases/download/v1.0.0/demo.spk",
                    "123",
                    "https://api.github.com/repos/example/demo/releases/assets/123")),
            release.assets());
        upstream.verify();
    }

    @Test
    void readsMarkdownByExactTagWithoutFollowingLatestOrResolvingTheTagAgain() {
        upstream
            .expect(requestTo(API + "/releases/tags/pkg%2Fv1.0-rc.1"))
            .andRespond(withSuccess("""
                    {"tag_name":"pkg/v1.0-rc.1","prerelease":true,"body":"## Changed\\n- **升级**"}
                    """,
                    MediaType.APPLICATION_JSON));

        assertEquals("## Changed\n- **升级**",
            service.releaseNotesByTag(REPO + ".git", "pkg/v1.0-rc.1"));
        upstream.verify();
    }

    @Test
    void commitTitleUsesThePinnedShaWithoutCredentialsOrTheBody() {
        PlatformSettingsService settings = mock(PlatformSettingsService.class,
            RETURNS_DEEP_STUBS);
        when(settings.automation().services().githubCredentialId()).thenReturn("configured");
        ReflectionTestUtils.setField(service, "settings", settings);
        upstream
            .expect(requestTo(API + "/git/commits/" + SHA))
            .andExpect(headerDoesNotExist("Authorization"))
            .andRespond(withSuccess("""
                    {"sha":"%s","message":"New menus\\r\\nnot public\\nextra details"}
                    """.formatted(SHA),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/commits/" + SHA))
            .andExpect(headerDoesNotExist("Authorization"))
            .andRespond(withSuccess("""
                    {"sha":"%s","message":"wrong commit"}
                    """.formatted("d".repeat(40)),
                    MediaType.APPLICATION_JSON));
        assertEquals("New menus",
            service.publicCommitTitle(REPO + ".git/", SHA));
        assertEquals("", service.publicCommitTitle(REPO, SHA));
        assertThrows(ServiceException.class, () ->
            service.publicCommitTitle(REPO, "main"));
        assertThrows(ServiceException.class, () ->
            service.publicCommitTitle(REPO + "/extra", SHA));
        upstream.verify();
    }

    @Test
    void neverReusesCredentialsOrPrivateReleaseCacheForPublicNotes() {
        PlatformSettingsService settings = mock(PlatformSettingsService.class,
            RETURNS_DEEP_STUBS);
        GitCredentialService credentials = mock(GitCredentialService.class);
        when(settings.automation().services().githubCredentialId()).thenReturn("api");
        when(credentials.resolveGithubApi("api")).thenReturn(new GitRepositoryAccessDto("user", "test-token"));
        ReflectionTestUtils.setField(service, "settings", settings);
        ReflectionTestUtils.setField(service, "credentials", credentials);
        String url = API + "/releases/tags/v1";
        upstream
            .expect(requestTo(url))
            .andExpect(header("Authorization", "Bearer test-token"))
            .andRespond(withSuccess("""
                    {"tag_name":"v1","body":"private notes"}
                    """,
                    MediaType.APPLICATION_JSON).header("ETag", "\"private\""));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v1"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(url))
            .andExpect(headerDoesNotExist("Authorization"))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withResourceNotFound());

        assertEquals(SHA, service.releaseByTag(REPO, "v1").commitSha());
        assertEquals("", service.releaseNotesByTag(REPO, "v1"));
        upstream.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"tag_name\":\"v1\",\"draft\":true,\"body\":\"draft\"}",
            "{\"tag_name\":\"v2\",\"body\":\"wrong tag\"}",
            "{\"tag_name\":\"v1\",\"body\":null}",
            "{\"tag_name\":\"v1\"}",
        })
    void ignoresDraftsMismatchedTagsAndAbsentNotes(String release) {
        upstream
            .expect(requestTo(API + "/releases/tags/v1"))
            .andRespond(withSuccess(release, MediaType.APPLICATION_JSON));

        assertEquals("", service.releaseNotesByTag(REPO, "v1"));
        upstream.verify();
    }

    @Test
    void rejectsOversizedReleaseResponsesAndRespectsAnonymousCooldown() {
        String url = API + "/releases/tags/v1";
        String release =
            "{\"tag_name\":\"v1\",\"body\":\"notes\"}" +
            " ".repeat(8 * 1024 * 1024);
        upstream
            .expect(requestTo(url))
            .andRespond(withSuccess(release, MediaType.APPLICATION_JSON));
        upstream.expect(requestTo(url)).andRespond(withTooManyRequests());

        ServiceException error = assertThrows(ServiceException.class, () ->
            service.releaseNotesByTag(REPO, "v1"));
        assertEquals("0030004", error.getErrorCode());
        assertThrows(UpstreamTransientException.class, () ->
            service.releaseNotesByTag(REPO, "v1"));
        assertThrows(UpstreamTransientException.class, () ->
            service.releaseNotesByTag(REPO, "v2"));
        upstream.verify();
    }

    @Test
    void refusesNonGithubUrlsAndInvalidTagsBeforeFetchingNotes() {
        assertThrows(ServiceException.class, () ->
            service.releaseNotesByTag("https://github.com.example.net/org/demo",
                "v1"));
        assertThrows(ServiceException.class, () ->
            service.releaseNotesByTag(REPO, "../latest"));
        upstream.verify();
    }

    @Test
    void releasePrefixSelectsHighestMatchingStableVersion() {
        upstream
            .expect(requestTo(API + "/releases?per_page=100&page=1"))
            .andRespond(withSuccess("""
                    [
                      {"tag_name":"client-v90.0.0"},
                      {"tag_name":"server-v2.0.0-rc.1","prerelease":true},
                      {"tag_name":"server-v1.10.0"},
                      {"tag_name":"server-v1.9.0"}
                    ]
                    """,
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/server-v1.10.0"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        SHA +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        UpstreamCandidateDto result = service.preview(REPO,
            "RELEASE",
            "server-",
            "");
        assertEquals("server-v1.10.0", result.ref());
        assertEquals(SHA, result.commitSha());
        upstream.verify();
    }

    @Test
    void prefixedReleaseRanksPackageRevisionsNumerically() {
        upstream
            .expect(requestTo(API + "/releases?per_page=100&page=1"))
            .andRespond(withSuccess("""
                    [
                      {"tag_name":"synology-v3.12.0-r9999"},
                      {"tag_name":"synology-v3.12.0-r10096"},
                      {"tag_name":"synology-v3.12.0-r10097","prerelease":true},
                      {"tag_name":"synology-v3.12.0-r10098","draft":true},
                      {"tag_name":"v9.0.0"}
                    ]
                    """,
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/synology-v3.12.0-r10096"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("RELEASE", "synology-v3.12.0-r10096", SHA),
            service.preview(REPO, "RELEASE", "synology-", ""));
        upstream.verify();
    }

    @Test
    void scansFourPartReleasesWithAndWithoutPrereleases() {
        String releases = """
        [
          {"tag_name":"server-4.9.10.20"},
          {"tag_name":"server-4.10.3.0"},
          {"tag_name":"server-4.10.3.9","prerelease":true},
          {"tag_name":"server-4.10.3.10","prerelease":true},
          {"tag_name":"server-4.10.3.11","draft":true},
          {"tag_name":"server-4.10.3.12.1"}
        ]
        """;
        for (String ref : List.of("server-4.10.3.0", "server-4.10.3.10")) {
            upstream
                .expect(requestTo(API + "/releases?per_page=100&page=1"))
                .andRespond(withSuccess(releases, MediaType.APPLICATION_JSON));
            upstream
                .expect(requestTo(API + "/git/ref/tags/" + ref))
                .andRespond(withSuccess(gitObject("commit", SHA),
                        MediaType.APPLICATION_JSON));
        }

        assertEquals("server-4.10.3.0",
            service.preview(REPO, "RELEASE", "server-", "").ref());
        assertEquals("server-4.10.3.10",
            service.previewWithPrereleases(REPO, "RELEASE", "server-", "").ref());
        upstream.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "LATEST_TAG", "RELEASE" })
    void ranksMixedTagLengthsInTheSameOrderAsThePublishedPackages(String source) {
        boolean release = "RELEASE".equals(source);
        String path = release ? "/releases" : "/tags";
        String field = release ? "tag_name" : "name";
        upstream
            .expect(requestTo(API + path + "?per_page=100&page=1"))
            .andRespond(withSuccess("""
                    [{"%1$s":"pkg-v1.2.3.1-r1"},{"%1$s":"pkg-v1.2.3-r42"}]
                    """.formatted(field),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/pkg-v1.2.3-r42"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));
        assertEquals("pkg-v1.2.3-r42",
            service.preview(REPO, source, "pkg-", "").ref());
        upstream.verify();
    }

    // prettier-ignore
    @ParameterizedTest
    @CsvSource({
        "RELEASE, '', 4.10.3.0, 4.9.10.99",
        "RELEASE, '', v1.2.3-r42, v1.2.3.1-r1",
        "TAG, '', v1.2.3-r42, v1.2.3.1-r1",
        "TAG, '', v1.2.3.42-r1, v1.2.3-r42",
        "RELEASE, '', v4.10.3.10, v4.10.3.9",
        "RELEASE, '', v4.10.3.10-r9, v4.10.3.9-r100",
        "RELEASE, synology-, synology-v3.12.0-r10096, synology-v3.12.0-r9999",
        "RELEASE, '', v1.2.3, v1.2.3-rc.10",
        "RELEASE, '', v1.2.3-rc.10, v1.2.3-rc.9",
        "RELEASE, '', v1.2.3+linux, v1.2.3-rc.10+linux",
        "TAG, '', 4.10.3.10, 4.10.3.9",
        "TAG, synology-, synology-v3.12.0-r10096, synology-v3.12.0-r9999",
    })
    void detectsDowngradesUsingTheSameOrderAsDiscovery(String source
            , String prefix
            , String newer
            , String older) {
        assertTrue(ReflectionTestUtils.<Boolean>invokeMethod(GithubUpstreamVersionService.class,
                "isVersionDecrease", source, prefix, newer, older));
        assertFalse(ReflectionTestUtils.<Boolean>invokeMethod(GithubUpstreamVersionService.class,
                "isVersionDecrease", source, prefix, older, newer));
    }

    @Test
    void includesPrereleasesByTagVersionAndSkipsDrafts() {
        upstream
            .expect(requestTo(API + "/releases?per_page=100&page=1"))
            .andRespond(withSuccess("""
                    [
                      {"tag_name":"v99.0.0","draft":true},
                      {"tag_name":"v1.3.0"},
                      {"tag_name":"v2.0.0-rc.2","prerelease":true},
                      {"tag_name":"v2.0.0-rc.10","prerelease":true}
                    ]
                    """,
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v2.0.0-rc.10"))
            .andRespond(withSuccess("{\"object\":{\"type\":\"commit\",\"sha\":\"" +
                        SHA +
                        "\"}}",
                    MediaType.APPLICATION_JSON));
        UpstreamCandidateDto result = service.previewWithPrereleases(REPO,
            "RELEASE",
            "",
            "");
        assertEquals("v2.0.0-rc.10", result.ref());
        assertEquals(SHA, result.commitSha());
        upstream.verify();
    }

    @Test
    void distinguishesMissingReleaseFromRateLimiting() {
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(API))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withTooManyRequests());
        assertNull(service.preview(REPO, "RELEASE", "", "").commitSha());
        ServiceException error = assertThrows(ServiceException.class, () ->
            service.preview(REPO, "RELEASE", "", ""));
        assertEquals("0030003", error.getErrorCode());
        upstream.verify();
    }

    @Test
    void discoversHighestStableTagAcrossPagesUsingNumericVersionOrder() {
        String firstPage =
            "[" +
            String.join(",",
                Collections.nCopies(100, "{\"name\":\"pkg-v3.9.9-r100\"}")) +
            "]";
        upstream
            .expect(requestTo(API + "/tags?per_page=100&page=1"))
            .andRespond(withSuccess(firstPage, MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/tags?per_page=100&page=2"))
            .andRespond(withSuccess("""
                    [{"name":"pkg-v3.10.0-r9"},{"name":"pkg-v3.10.0-r10"},
                     {"name":"pkg-v4.0.0-rc.1"},{"name":"other-v9.0.0"}]
                    """,
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/pkg-v3.10.0-r10"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("TAG", "pkg-v3.10.0-r10", SHA),
            service.preview(REPO, "LATEST_TAG", "pkg-", ""));
        upstream.verify();
    }

    @Test
    void discoversFourPartStableTagsWithoutMatchingPrereleaseSuffixes() {
        upstream
            .expect(requestTo(API + "/tags?per_page=100&page=1"))
            .andRespond(withSuccess("""
                    [{"name":"4.10.3.9"},{"name":"4.10.3.10"},
                     {"name":"4.11.0.0-rc.1"},{"name":"4.11.0.1.0"}]
                    """,
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/4.10.3.10"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("TAG", "4.10.3.10", SHA),
            service.preview(REPO, "LATEST_TAG", "", ""));
        upstream.verify();
    }

    @Test
    void returnsNoCandidateWhenRepositoryHasNoMatchingStableTag() {
        upstream
            .expect(requestTo(API + "/tags?per_page=100&page=1"))
            .andRespond(withSuccess("[{\"name\":\"v4.0.0-beta.2\"}]",
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("TAG", null, null),
            service.preview(REPO, "LATEST_TAG", "", ""));
        upstream.verify();
    }

    @Test
    void followsAnnotatedTagToCommit() {
        String tagObject = "abcdef0123456789abcdef0123456789abcdef01";
        upstream
            .expect(requestTo(API + "/git/ref/tags/v2.0"))
            .andRespond(withSuccess(gitObject("tag", tagObject),
                    MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/tags/" + tagObject))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("TAG", "v2.0", SHA),
            service.preview(REPO, "TAG", "v2.0", ""));
        upstream.verify();
    }

    @Test
    void keepsSlashInBranchNameAndResolvesInHeadsNamespace() {
        upstream
            .expect(requestTo(API + "/git/ref/heads/release%2Fnext"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("BRANCH", "release/next", SHA),
            service.preview(REPO, "BRANCH", "release/next", ""));
        upstream.verify();
    }

    @Test
    void rejectsNonGithubAddressesAndMissingReferences() {
        ServiceException invalid = assertThrows(ServiceException.class, () ->
            service.preview("https://github.com.example.net/user/repo",
                "RELEASE",
                "",
                ""));
        assertEquals("0030001", invalid.getErrorCode());

        upstream
            .expect(requestTo(API + "/git/ref/heads/missing"))
            .andRespond(withResourceNotFound());
        ServiceException missing = assertThrows(ServiceException.class, () ->
            service.preview(REPO, "BRANCH", "missing", ""));
        assertEquals("0030002", missing.getErrorCode());
        upstream.verify();
    }

    @Test
    void repeatsOnlyTheInterruptedGetAndKeepsTheResolvedBranch() {
        upstream
            .expect(requestTo(API))
            .andRespond(withSuccess("{\"default_branch\":\"trunk\"}",
                    MediaType.APPLICATION_JSON));
        String ref = API + "/git/ref/heads/trunk";
        upstream.expect(requestTo(ref)).andRespond(request -> {
            throw new HttpTimeoutException("timeout");
        });
        upstream
            .expect(requestTo(ref))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));
        assertEquals(SHA,
            service.preview(REPO, "DEFAULT_BRANCH", "", "").commitSha());
        upstream.verify();
    }

    @Test
    void respectsServerBackoffAndNeverReplaysCertificateFailures() {
        String ref = API + "/git/ref/heads/main";
        upstream
            .expect(requestTo(ref))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After",
                    "90"));
        upstream.expect(requestTo(ref)).andRespond(request -> {
            throw new SSLHandshakeException("certificate");
        });
        UpstreamTransientException busy = assertThrows(UpstreamTransientException.class,
            () -> service.preview(REPO, "BRANCH", "main", ""));
        assertTrue(busy.getRetryAfter().isAfter(Instant.now()));
        ServiceException blocked = assertThrows(ServiceException.class, () ->
            service.preview(REPO, "BRANCH", "main", ""));
        assertFalse(blocked instanceof UpstreamTransientException);
        upstream.verify();
    }

    @Test
    void cachedResponseRequiresServerConfirmationAndNeverSubstitutesForAnError() {
        String uri = API + "/git/ref/heads/main";
        upstream
            .expect(requestTo(uri))
            .andExpect(headerDoesNotExist("Authorization"))
            .andExpect(headerDoesNotExist("If-None-Match"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON).header("ETag", "W/\"rev1\""));
        upstream
            .expect(requestTo(uri))
            .andExpect(header("If-None-Match", "W/\"rev1\""))
            .andRespond(withStatus(HttpStatus.NOT_MODIFIED));
        upstream
            .expect(requestTo(uri))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        upstream
            .expect(requestTo(uri))
            .andExpect(header("If-None-Match", "W/\"rev1\""))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertEquals(SHA,
                service.preview(REPO, "BRANCH", "main", "").commitSha());
        }
        assertThrows(UpstreamTransientException.class, () ->
            service.preview(REPO, "BRANCH", "main", ""));
        upstream.verify();
    }

    @Test
    void quotaWaitsForTheLaterHeaderAndAuthenticationErrorsAreNotRetried() {
        long reset = Instant.now().plusSeconds(120).getEpochSecond();
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN)
                    .header("X-RateLimit-Remaining", "0")
                    .header("X-RateLimit-Reset", Long.toString(reset))
                    .header("Retry-After", "5"));
        assertEquals("0030076",
            assertThrows(ServiceException.class, () ->
                service.preview(REPO, "RELEASE", "", "")).getErrorCode());
        UpstreamTransientException blocked = assertThrows(UpstreamTransientException.class,
            () -> service.preview(REPO, "RELEASE", "", ""));
        assertTrue(blocked.getRetryAfter().getEpochSecond() > reset);
        assertEquals(blocked.getRetryAfter(),
            assertThrows(UpstreamTransientException.class, () ->
                service.preview(REPO, "RELEASE", "", "")).getRetryAfter());
        upstream.verify();
    }

    @Test
    void sharesCooldownAcrossRepositories() {
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withTooManyRequests().header("Retry-After", "90"));
        assertThrows(ServiceException.class, () ->
            service.preview(REPO, "RELEASE", "", ""));
        ServiceException error = assertThrows(ServiceException.class, () ->
            service.preview("https://github.com/example/another",
                "BRANCH",
                "main",
                ""));
        assertEquals("0030003", error.getErrorCode());
        upstream.verify();
    }

    private String gitObject(String type, String sha) {
        return """
        {"object":{"type":"%s","sha":"%s"}}
        """.formatted(type, sha);
    }

    @Test
    void fallsBackToExplicitBranchOnlyWhenReleaseAndTagAreMissing() {
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(API))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        upstream
            .expect(requestTo(API + "/git/ref/tags/v3"))
            .andRespond(withResourceNotFound());
        upstream
            .expect(requestTo(API + "/git/ref/heads/main"))
            .andRespond(withSuccess(gitObject("commit", SHA),
                    MediaType.APPLICATION_JSON));

        assertEquals(new UpstreamCandidateDto("BRANCH", "main", SHA),
            service.preview(REPO, "FALLBACK", "v3", "main"));
        upstream.verify();
    }

    @Test
    void doesNotTryFallbackOnRateLimit() {
        upstream
            .expect(requestTo(API + "/releases/latest"))
            .andRespond(withTooManyRequests());

        ServiceException error = assertThrows(ServiceException.class, () ->
            service.preview(REPO, "FALLBACK", "v3", "main"));
        assertEquals("0030003", error.getErrorCode());
        upstream.verify();
    }
}

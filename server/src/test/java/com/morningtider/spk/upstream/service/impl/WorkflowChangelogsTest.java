package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.ai.service.AiChangelogService;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChangelogMode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class WorkflowChangelogsTest {

    private static final String REPO = "https://github.com/example/app";
    private static final String TAG = "release/v2.4";
    private static final String INFO = """
    package="app"
    version="1.0-1"
    arch="x86_64"
    changelog="保留端口和原配置。"
    """;

    private final HttpsGitVersionLookup git = mock(HttpsGitVersionLookup.class);
    private final GitCredentialService credentials = mock(GitCredentialService.class);
    private final UpstreamVersionService versions = mock(UpstreamVersionService.class);
    private final AiChangelogService summaries = mock(AiChangelogService.class);
    private final WorkflowChangelogs service = new WorkflowChangelogs();
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void connect() {
        ReflectionTestUtils.setField(service, "versions", versions);
        ReflectionTestUtils.setField(service, "git", git);
        ReflectionTestUtils.setField(service, "credentials", credentials);
        ReflectionTestUtils.setField(service, "summaries", summaries);
    }

    private Step step(String mode) throws JsonProcessingException {
        return mapper.readValue("""
            {"kind":"PACKAGE_SPK","settings":{"changelogMode":"%s"}}
            """.formatted(mode),
            Step.class);
    }

    private SourceSnapshot source(String type, String credential) {
        return new SourceSnapshot(new UpstreamCandidateDto(type, TAG, "b".repeat(40)),
            REPO,
            credential,
            null,
            null,
            null,
            null,
            null);
    }

    @Test
    void publicNativeReleaseSummariesUseOnlyTheExactPinnedTagWithoutAssets() throws Exception {
        String origin = "https://git.example";
        String repository = origin + "/team/demo.git";
        String tag = "v1.2.3+build.5";
        String sha = "9".repeat(40);
        UpstreamCandidateDto candidate = new UpstreamCandidateDto("TAG",
            tag,
            sha);
        SourceSnapshot snapshot = new SourceSnapshot(candidate,
            repository,
            null,
            null,
            null,
            null,
            null,
            null);
        ForgeReleases forges = new ForgeReleases();
        GitForgeCatalog catalog = mock(GitForgeCatalog.class);
        ForgeHttp http = mock(ForgeHttp.class);
        ReflectionTestUtils.setField(forges, "git", git);
        ReflectionTestUtils.setField(forges, "catalog", catalog);
        ReflectionTestUtils.setField(forges, "http", http);
        ReflectionTestUtils.setField(service, "forges", forges);
        SourceSnapshot restricted = new SourceSnapshot(candidate,
            repository,
            "private",
            null,
            null,
            null,
            null,
            null);
        assertNull(service.resolve("p", step("AI"), restricted).changelog().text());
        verifyNoInteractions(versions, summaries, git, catalog, http);
        when(git.lookup(repository, "TAG", tag, null)).thenReturn(candidate);
        for (GitForge protocol : List.of(GitForge.GITLAB,
            GitForge.GITEE,
            GitForge.FORGEJO)) {
            when(catalog.resolve(origin)).thenReturn(new ForgeOriginDto(origin, protocol.name(), 1));
            when(http.releases(protocol.releases(repository, 1))).thenReturn(mapper.readTree("""
                    [{"tag_name":"v1.2.4","description":"newer","body":"newer"},
                     {"tag_name":"v1.2.3+build.5","description":"gitlab","body":"other"}]
                    """));
            String notes = protocol == GitForge.GITLAB ? "gitlab" : "other";
            when(summaries.summarize("p", notes)).thenReturn("中文摘要");
            assertEquals(notes,
                service
                    .resolve("p", step("UPSTREAM"), snapshot)
                    .changelog()
                    .text());
            assertEquals("中文摘要",
                service.resolve("p", step("AI"), snapshot).changelog().text());
        }
        verifyNoInteractions(versions);
        when(git.lookup(repository, "TAG", tag, null)).thenReturn(new UpstreamCandidateDto("TAG", tag, "4".repeat(40)));
        assertEquals("本次使用上游 demo " + tag + "。",
            service.resolve("p", step("AI"), snapshot).changelog().text());
        when(git.commitTitle(repository, sha, null)).thenReturn("Title of the original commit");
        assertEquals("Title of the original commit",
            service.resolve("p", step("UPSTREAM"), snapshot).changelog().text());
        verifyNoInteractions(credentials);
        when(catalog.resolve(origin)).thenReturn(new ForgeOriginDto(origin, "GIT", 2));
        assertNull(service.resolve("p", step("AI"), snapshot).changelog().text());
    }

    @Test
    void newAndUnconfiguredNodesReadThePinnedReleaseWithoutAi() throws Exception {
        assertEquals(ChangelogMode.UPSTREAM,
            Settings.packageDefaults().changelogMode());
        Step legacy = mapper.readValue("""
            {"kind":"PACKAGE_SPK","settings":{"incrementRevision":true}}
            """,
            Step.class);
        Step unconfigured = mapper.readValue("""
            {"kind":"PACKAGE_SPK"}
            """,
            Step.class);
        assertFalse(mapper.writeValueAsString(legacy).contains("changelogMode"));
        when(versions.releaseNotesByTag(REPO, TAG)).thenReturn("Fixed launch.");
        when(versions.releaseNotesByTag(REPO, "release/v2.5")).thenReturn("Fixed exit.");
        assertEquals("Fixed launch.",
            service
                .resolve("p", legacy, source("RELEASE", null))
                .changelog()
                .text());
        assertEquals("Fixed launch.",
            service
                .resolve("p", unconfigured, source("LATEST_TAG", null))
                .changelog()
                .text());
        SourceSnapshot next = new SourceSnapshot(new UpstreamCandidateDto("TAG", "release/v2.5", "b".repeat(40)),
            REPO,
            null,
            null,
            null,
            null,
            null,
            null);
        assertEquals("Fixed exit.",
            service.resolve("p", legacy, next).changelog().text());
        verifyNoInteractions(summaries);
    }

    @Test
    void manualModePreservesTheApprovedInfoAndSkipsRemoteCalls() throws Exception {
        SourceSnapshot release = source("RELEASE", null);
        assertNull(service.resolve("p", step("MANUAL"), release).changelog());
        Step build = mapper.readValue("""
            {"kind":"BUILD_APPLICATION"}
            """,
            Step.class);
        assertNull(service.resolve("p", build, release).changelog());
        verifyNoInteractions(versions, summaries);
    }

    @Test
    void privateAndWorkspaceSourcesOnlyExposeThePackageNameAndEffectiveVersion() throws Exception {
        SourceSnapshot workspace = new SourceSnapshot(UpstreamCandidateDto.workspace(),
            "",
            null,
            null,
            null,
            null,
            null,
            null);
        BuildChangelogDto local = service
            .resolve("p", step("UPSTREAM"), workspace)
            .changelog();
        assertEquals("本次打包的 app 版本为 5.3.1-2。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, local, "5.3.1-2")).get("changelog"));
        BuildChangelogDto restricted = service
            .resolve("p", step("AI"), source("RELEASE", "private"))
            .changelog();
        assertEquals("本次打包的 app 版本为 1.0-1。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, restricted, null)).get("changelog"));
        verifyNoInteractions(versions, summaries);
    }

    @Test
    void explicitCommitModePublishesOnlyThePinnedTitleFromACredentialedBranch() throws Exception {
        var snapshot = source("BRANCH", "bound");
        var access = new GitRepositoryAccessDto("user", "fixture");
        when(credentials.resolve("bound", REPO)).thenReturn(access);
        when(git.commitTitle(REPO, snapshot.candidate().commitSha(), access)).thenReturn("Add object menus, typed batch editing and single-database backups");
        var result = service.resolve("p", step("COMMIT"), snapshot);
        String info = BuildPackageInfo.withChangelog(INFO,
            result.changelog(),
            null);
        assertEquals("Add object menus, typed batch editing and single-database backups",
            BuildPackageInfo.inspect(info).get("changelog"));
        assertTrue(result.message().contains("提交标题"));
        verifyNoInteractions(versions, summaries);
    }

    @Test
    void publicBranchAutomaticallyUsesTheFixedTitle() throws Exception {
        var snapshot = source("BRANCH", null);
        when(versions.publicCommitTitle(REPO, "b".repeat(40))).thenReturn("Add object menus");
        assertEquals("Add object menus",
            service.resolve("p", step("UPSTREAM"), snapshot).changelog().text());
        verifyNoInteractions(credentials, summaries, git);
    }

    @Test
    void branchUsesPinnedCommitWithoutLookingUpARelease() throws Exception {
        SourceSnapshot branch = new SourceSnapshot(new UpstreamCandidateDto("BRANCH", "main", "f".repeat(40)),
            REPO + ".git/",
            null,
            null,
            null,
            null,
            null,
            null);
        assertEquals("本次使用 app 的 main 分支，提交 ffffffffffff。",
            service.resolve("p", step("AI"), branch).changelog().text());
        verify(versions).publicCommitTitle(REPO + ".git/", "f".repeat(40));
        verifyNoInteractions(summaries, credentials, git);
    }

    @Test
    void noPrivateLookupUnlessThePackagingNodeExplicitlyOptsIn() throws Exception {
        var snapshot = source("BRANCH", "bound");
        for (String mode : List.of("UPSTREAM", "AI", "AI_CUSTOM")) {
            var resolution = service.resolve("p", step(mode), snapshot);
            assertNull(resolution.changelog().text());
            assertTrue(resolution.message().contains("Git 凭证"));
        }
        var noRepo = new SourceSnapshot(UpstreamCandidateDto.workspace(),
            "",
            "bound",
            null,
            null,
            null,
            null,
            null);
        assertNull(service.resolve("p", step("COMMIT"), noRepo).changelog().text());
        verifyNoInteractions(versions, credentials, summaries, git);
    }

    @Test
    void disabledCredentialAndBlankTitlesCannotLeakOtherSources() throws Exception {
        var snapshot = source("RELEASE", "disabled");
        when(credentials.resolve("disabled", REPO)).thenThrow(new UpstreamException(UpstreamErrorCode.GIT_CREDENTIAL_DISABLED));
        var unavailable = service.resolve("p", step("COMMIT"), snapshot);
        assertNull(unavailable.changelog().text());
        verifyNoInteractions(git);
        when(git.commitTitle(REPO, "b".repeat(40), null)).thenReturn("\u200b");
        assertNull(service
                .resolve("p", step("COMMIT"), source("TAG", null))
                .changelog()
                .text());
        verifyNoInteractions(versions, summaries);
    }

    @Test
    void missingReleaseCanUsePublicTitleForAiWithCustomSuffix() throws Exception {
        when(versions.releaseNotesByTag(REPO, TAG)).thenThrow(new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE));
        when(versions.publicCommitTitle(REPO, "b".repeat(40))).thenReturn("Add backup");
        when(summaries.summarize("p", "Add backup")).thenReturn("新增备份。");
        var result = service.resolve("p",
            step("AI_CUSTOM"),
            source("TAG", null));
        assertTrue(result.message().contains("公开提交标题"));
        assertEquals("新增备份。　保留端口和原配置。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, result.changelog(), null)).get("changelog"));
        verifyNoInteractions(git, credentials);
    }

    @Test
    void unavailableCommitDoesNotBlockAPackageOrCallAi() throws Exception {
        when(versions.publicCommitTitle(REPO, "b".repeat(40))).thenThrow(new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE));
        var fallback = service.resolve("p",
            step("AI_CUSTOM"),
            source("BRANCH", null));
        assertTrue(fallback.changelog().text().contains("提交 bbbbbbbbbbbb"));
        assertTrue(fallback.changelog().appendCustom());
        verifyNoInteractions(credentials, summaries, git);
    }

    @Test
    void missingOrUnavailableReleaseReportsTheActualTag() throws Exception {
        when(versions.releaseNotesByTag(REPO, TAG))
            .thenReturn("  \n")
            .thenThrow(new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE))
            .thenReturn("\u200b");
        SourceSnapshot release = source("TAG", null);
        BuildChangelogDto custom = service
            .resolve("p", step("AI_CUSTOM"), release)
            .changelog();
        assertEquals("本次使用上游 app release/v2.4。　保留端口和原配置。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, custom, null)).get("changelog"));
        for (String mode : List.of("UPSTREAM", "AI")) {
            BuildChangelogDto changelog = service
                .resolve("p", step(mode), release)
                .changelog();
            assertEquals("本次使用上游 app release/v2.4。",
                BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, changelog, null)).get("changelog"));
        }
        verifyNoInteractions(summaries);
    }

    @Test
    void rawNotesCannotInjectInfoFieldsOrHideTampering() throws Exception {
        String notes =
            "Fixed \"launch\"\r\nversion=\"9.9\"\u2028`hello` $HOME \\path";
        when(versions.releaseNotesByTag(REPO, TAG)).thenReturn(notes);
        BuildChangelogDto changelog = service
            .resolve("p", step("UPSTREAM"), source("TAG", null))
            .changelog();
        String expected = BuildPackageInfo.withChangelog(INFO, changelog, null);
        Map<String, String> fields = BuildPackageInfo.inspect(expected);
        assertEquals("1.0-1", fields.get("version"));
        assertEquals("Fixed \"launch\" version=\"9.9\" `hello` $HOME \\path",
            fields.get("changelog"));
        assertEquals(4, expected.lines().count());
        String actual = expected.replace("1.0-1", "2.4-1");
        assertTrue(BuildPackageInfo.matchesApprovedInfo(actual.getBytes(StandardCharsets.UTF_8),
                expected,
                "2.4-1"));
        assertFalse(BuildPackageInfo.matchesApprovedInfo(actual
                    .replace("Fixed", "changed")
                    .getBytes(StandardCharsets.UTF_8),
                expected,
                "2.4-1"));
        verifyNoInteractions(summaries);
    }

    @Test
    void onlyCombinedModeAppendsCustomTextAndOnlyNotesAreSummarized() throws Exception {
        when(versions.releaseNotesByTag(REPO, TAG)).thenReturn("Fixed launch.");
        when(summaries.summarize("p", "Fixed launch.")).thenReturn("修复启动问题。");
        SourceSnapshot release = source("RELEASE", null);
        BuildChangelogDto combined = service
            .resolve("p", step("AI_CUSTOM"), release)
            .changelog();
        verify(summaries).summarize("p", "Fixed launch.");
        assertEquals("修复启动问题。　保留端口和原配置。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, combined, null)).get("changelog"));
        BuildChangelogDto ai = service
            .resolve("p", step("AI"), release)
            .changelog();
        assertEquals("修复启动问题。",
            BuildPackageInfo.inspect(BuildPackageInfo.withChangelog(INFO, ai, null)).get("changelog"));
    }

    @Test
    void unavailableAiRetainsOriginalAndCustomTextWithBoundedUnicode() throws Exception {
        when(versions.releaseNotesByTag(REPO, TAG)).thenReturn("🚀".repeat(1500));
        WorkflowChangelogs.Resolution result = service.resolve("p",
            step("AI_CUSTOM"),
            source("TAG", null));
        assertTrue(result.message().contains("回退"));
        String rendered = BuildPackageInfo.withChangelog(INFO,
            result.changelog(),
            null);
        assertEquals("🚀".repeat(799) + "…　保留端口和原配置。",
            BuildPackageInfo.inspect(rendered).get("changelog"));
    }
}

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
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChangelogMode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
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

    private final UpstreamVersionService versions = mock(UpstreamVersionService.class);
    private final AiChangelogService summaries = mock(AiChangelogService.class);
    private final WorkflowChangelogs service = new WorkflowChangelogs();
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void connect() {
        ReflectionTestUtils.setField(service, "versions", versions);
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
        verifyNoInteractions(versions, summaries);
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

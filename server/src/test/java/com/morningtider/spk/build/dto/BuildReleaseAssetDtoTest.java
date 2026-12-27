package com.morningtider.spk.build.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 校验声明式附件的按需解析和固定版本、来源及摘要边界。
 */
class BuildReleaseAssetDtoTest {

    @Test
    void onlyExplicitRequestsLoadReleaseMetadata() {
        assertTrue(BuildReleaseAssetDto.needsSnapshot("#!/bin/sh\n# sspks-release=cli.tar.gz\ntrue"));
        assertTrue(BuildReleaseAssetDto.needsSnapshot("cat $SPK_RELEASE_ASSETS"));
        assertFalse(BuildReleaseAssetDto.needsSnapshot(null));
        assertFalse(BuildReleaseAssetDto.needsSnapshot("echo '# sspks-release=cli.tar.gz'"));
        assertFalse(BuildReleaseAssetDto.needsSnapshot("# sspks-download=archive.tar.gz"));
    }

    @Test
    void snapshotsOnlyDigestPinnedAttachmentsFromTheSelectedOwnerRepositoryAndTag() {
        String repo = "https://github.com/owner/app";
        String path = repo + "/releases/download/v2/tool.zip";
        String digest = "sha256:" + "a".repeat(64);
        List<UpstreamAssetDto> candidates = List.of(new UpstreamAssetDto("tool.zip", 100, digest, path),
            new UpstreamAssetDto("tool.zip",
                100,
                digest,
                path.replace("/owner/", "/other/")),
            new UpstreamAssetDto("tool.zip",
                100,
                digest,
                path.replace("/app/", "/other/")),
            new UpstreamAssetDto("tool.zip",
                100,
                digest,
                path.replace("/v2/", "/v1/")),
            new UpstreamAssetDto("tool.zip", 100, digest, path + "?download=1"),
            new UpstreamAssetDto("tool.zip", 100, null, path),
            new UpstreamAssetDto("tool.zip", 100, digest.substring(1), path),
            new UpstreamAssetDto("tool.zip",
                100,
                digest.replace('a', 'z'),
                path));
        UpstreamCandidateDto release = new UpstreamCandidateDto("RELEASE",
            "v2",
            "b".repeat(40),
            candidates);
        assertEquals(List.of(new BuildReleaseAssetDto("tool.zip", 100, digest)),
            BuildReleaseAssetDto.snapshot(new UpstreamCheckDto(release, null, null, repo + ".git/", null)));
        assertTrue(BuildReleaseAssetDto.snapshot(new UpstreamCheckDto(release, null, null, repo, "secret-id")).isEmpty());
        assertTrue(BuildReleaseAssetDto.snapshot(new UpstreamCheckDto(release,
                    null,
                    null,
                    repo.replace("github.com", "other.example"),
                    null)).isEmpty());
        UpstreamCandidateDto branch = new UpstreamCandidateDto("BRANCH",
            "v2",
            "b".repeat(40),
            candidates);
        assertTrue(BuildReleaseAssetDto.snapshot(new UpstreamCheckDto(branch, null, null, repo, null)).isEmpty());
    }
}

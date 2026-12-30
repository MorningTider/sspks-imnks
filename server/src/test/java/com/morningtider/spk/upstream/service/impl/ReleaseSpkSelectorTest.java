package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 确保按版本取件时绝不回退到其他架构或其他 DSM 版本。 */
class ReleaseSpkSelectorTest {

    private static final String RULE = "server72_{version}_x86_64.spk";
    private static final String FILENAME = "server72_4.10.3.0_x86_64.spk";
    private static final String DIGEST = "sha256:" + "b".repeat(64);

    private UpstreamAssetDto asset(String name, String digest) {
        return new UpstreamAssetDto(name,
            150L,
            digest,
            "https://example.org/" + name);
    }

    private List<UpstreamAssetDto> select(List<UpstreamAssetDto> assets) {
        return ReleaseSpkSelector.filter(new UpstreamCandidateDto("RELEASE",
                "v4.10.3.0",
                "a".repeat(40),
                assets),
            RULE);
    }

    @ParameterizedTest
    @CsvSource({
        "18.6-10027, 18.6-10027, 18.6-9999",
        "1.2.3-r10, 1.2.3-r10, 1.2.3-r9",
        "1.2.3-r10+build.5, 1.2.3-10, 1.2.3-9",
        "1.2.3.4-102+linux, 1.2.3.4-102, 1.2.3.4-99",
        "1.2.3+metadata.4.5, 1.2.3, 1.2.2",
    })
    void resolvesStableTagAndOrdersBuildNumbers(String tag,
        String version,
        String older) {
        String ref = "pkg-v" + tag;
        for (String source : List.of("TAG", "RELEASE")) {
            assertTrue(GitVersions.isVersionDecrease(source,
                    "pkg-",
                    ref,
                    "pkg-v" + older));
            assertFalse(GitVersions.isVersionDecrease(source,
                    "pkg-",
                    "pkg-v" + older,
                    ref));
        }
        UpstreamAssetDto match = asset(RULE.replace("{version}", version),
            DIGEST);
        assertEquals(match,
            ReleaseSpkSelector.select(new UpstreamCandidateDto("RELEASE",
                    ref,
                    "a".repeat(40),
                    List.of(match, asset("server72_4.5_x86_64.spk", DIGEST))),
                RULE));
    }

    @Test
    void refusesAmbiguousRawAndNormalizedRevisions() {
        UpstreamCandidateDto release = new UpstreamCandidateDto("RELEASE",
            "v1.2.3-r12",
            "a".repeat(40),
            List.of(asset("app-1.2.3-r12.spk", DIGEST),
                asset("app-1.2.3-12.spk", DIGEST)));
        assertThrows(UpstreamException.class, () ->
            ReleaseSpkSelector.select(release, "app-{version}.spk"));
    }

    @Test
    void requiresOneExactAssetAndACompleteDigest() {
        UpstreamAssetDto match = asset(FILENAME, DIGEST);
        assertEquals(List.of(match),
            select(List.of(asset("test-" + FILENAME, DIGEST), match)));
        assertThrows(UpstreamException.class, () ->
            select(List.of(asset("test-" + FILENAME, DIGEST))));
        assertThrows(UpstreamException.class, () ->
            select(List.of(match, match)));
        assertThrows(UpstreamException.class, () ->
            select(List.of(asset(FILENAME, null))));
        assertThrows(UpstreamException.class, () ->
            select(List.of(asset(FILENAME, "sha256:123"))));
        assertFalse(ReleaseSpkSelector.valid("{version}_{version}.spk"));
        assertFalse(ReleaseSpkSelector.valid("../" + RULE));
    }
}

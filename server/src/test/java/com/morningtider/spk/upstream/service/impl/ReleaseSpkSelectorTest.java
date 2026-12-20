package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import org.junit.jupiter.api.Test;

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

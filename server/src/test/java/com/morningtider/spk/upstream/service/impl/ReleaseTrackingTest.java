package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.*;

import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.entity.ReleaseStatusDo;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReleaseTrackingTest {

    private UpstreamCandidateDto release(String ref,
        String sha,
        String digest) {
        return new UpstreamCandidateDto("RELEASE",
            ref,
            sha.repeat(40),
            List.of(new UpstreamAssetDto("package.tgz",
                    42,
                    digest,
                    "https://files.example.org/archive",
                    "rev")));
    }

    private ReleaseStatusDo advance(ReleaseStatusDo previous,
        UpstreamCandidateDto candidate) {
        return ReleaseTracking.advance("example",
            "v",
            previous,
            candidate,
            1000L);
    }

    @Test
    void withdrawalKeepsHighestAndChecksOriginalContentsOnReturn() {
        UpstreamCandidateDto current = release("v2.10.0",
            "a",
            "sha256:" + "1".repeat(64));
        ReleaseStatusDo before = advance(null, current);
        ReleaseStatusDo down = advance(before, release("v2.9.9", "b", "old"));
        assertEquals("WITHDRAWN", down.status());
        assertEquals(current.ref(), down.highestRef());
        assertEquals("RESTORED", advance(down, current).status());
        ReleaseStatusDo fresh = advance(down, release("v2.11.0", "c", "next"));
        assertEquals("CURRENT", fresh.status());
        assertFalse(fresh.reissue());
        ReleaseStatusDo replaced = advance(down,
            release(current.ref(), "a", "sha256:" + "2".repeat(64)));
        assertTrue(replaced.reissue());
        assertEquals("REISSUED", replaced.status());
        assertNotEquals(before.generation(), replaced.generation());
        ReleaseStatusDo removed = advance(replaced,
            release("v2.9.9", "b", "old"));
        UpstreamCandidateDto sameFile = new UpstreamCandidateDto("RELEASE",
            current.ref(),
            current.commitSha(),
            List.of(new UpstreamAssetDto("package.tgz",
                    42,
                    "sha256:" + "2".repeat(64),
                    "https://files.example.org/other?expires=123",
                    "rev2")));
        ReleaseStatusDo back = advance(removed, sameFile);
        assertEquals("RESTORED", back.status());
        assertEquals("RESTORED", advance(back, sameFile).status());
        assertEquals(replaced.generation(), back.generation());
        assertTrue(back.reissue());
        assertNotEquals(before.generation(),
            advance(replaced, current).generation());
    }

    @Test
    void noReleaseAndMovedTagHaveSeparateTransitions() {
        UpstreamCandidateDto tag = new UpstreamCandidateDto("TAG",
            "sdk-8.1",
            "a".repeat(40));
        ReleaseStatusDo a = ReleaseTracking.advance("other",
            "sdk-",
            null,
            tag,
            2L);
        ReleaseStatusDo empty = ReleaseTracking.advance("other",
            "sdk-",
            a,
            new UpstreamCandidateDto("TAG", null, null),
            3L);
        assertEquals("WITHDRAWN", empty.status());
        UpstreamCandidateDto moved = new UpstreamCandidateDto("TAG",
            tag.ref(),
            "b".repeat(40));
        ReleaseStatusDo b = ReleaseTracking.advance("other",
            "sdk-",
            empty,
            moved,
            4L);
        assertTrue(b.reissue());
        assertEquals(b.generation(),
            ReleaseTracking.advance("other", "sdk-", b, moved, 5L).generation());
        assertFalse(ReleaseTracking.advance("other",
                "sdk-",
                b,
                new UpstreamCandidateDto("TAG", "sdk-8.2", "c".repeat(40)),
                6L).reissue());
    }
}

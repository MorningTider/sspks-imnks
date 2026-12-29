package com.morningtider.spk.upstream.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkflowBuildsTest {

    @Test
    void parsesRevisionTagsWithoutDroppingTheUpstreamRevision() {
        WorkflowBuilds builds = new WorkflowBuilds();
        assertEquals("3.11.0-10095",
            builds.versionFromTag("synology-v3.11.0-r10095"));
        assertEquals("1.2-7", builds.versionFromTag("v1.2-r0007"));
        assertEquals("1.2.3", builds.versionFromTag("v1.2.3+build.5"));
        assertEquals("1.2.3-2", builds.versionFromTag("v1.2.3-r2+build.5"));
        assertEquals("5.3.1", builds.versionFromTag("release-5.3.1"));
        for (String tag : List.of("1.2-r0",
            "1.2-r1234567890",
            "1.2-rc1",
            "1.2-R9")) {
            assertThrows(UpstreamException.class, () ->
                builds.versionFromTag(tag));
        }
    }
}

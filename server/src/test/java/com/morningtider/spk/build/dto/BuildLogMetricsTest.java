package com.morningtider.spk.build.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class BuildLogMetricsTest {

    @Test
    void onlyCountsBuildKitCompletionsAndSeparatesRecoveredErrors() {
        String log =
            "#1 CACHED\n#2 DONE 0.4s\n#3 1.2 CACHED\n#3 RUN echo DONE\n" +
            "connection reset\nnpm ERR! code EINTEGRITY\n";
        assertEquals(new BuildLogMetrics(1, 2, "依赖校验失败"),
            BuildLogMetrics.summarize(log, true));
        assertNull(BuildLogMetrics.summarize(log, false).category());
        assertEquals(new BuildLogMetrics(0, 0, null),
            BuildLogMetrics.summarize("unknown", true));
    }
}

package com.morningtider.spk.build.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import org.junit.jupiter.api.Test;

class BuildLogMetricsTest {

    @Test
    void detectsLocalizedGitArchiveFailure() {
        assertEquals("Git 归档参数不受支持",
            BuildLogMetrics.summarize("错误：未知选项 mtime=2026-01-01T00:00:00Z",
                true).category());
    }

    @Test
    void countsAllStepsButDiagnosesOnlyTheFailedStage() {
        BuildAttemptLogDetailDto log = new BuildAttemptLogDetailDto("attempt",
            "#1 CACHED\n#2 DONE\npermission denied\n",
            Map.of("custom-stage-1",
                "permission denied",
                "custom-stage-2",
                "connection reset"),
            Map.of(),
            false);
        assertEquals(new BuildLogMetrics(1, 2, "网络异常"),
            BuildLogMetrics.summarize(log, true, "custom-stage-2"));
        assertNull(BuildLogMetrics.summarize(log, true, "custom-stage-3").category());
        assertNull(BuildLogMetrics.summarize(log, false, null).category());
        assertEquals("Docker 挂载失败",
            BuildLogMetrics.summarize(null, true, "docker-mount").category());
    }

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

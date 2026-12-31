package com.morningtider.spk.build.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import org.junit.jupiter.api.Test;

class BuildLogMetricsTest {

    @Test
    void separatesRejectedPoliciesFromDiskErrorsAndRecognizesCompilation() {
        for (String output : new String[] {
            "source.cs(10,5): error CS0103: name unavailable",
            "src/test.c:42:5: error: unknown type name",
            "error TS2322: number expected",
            "error[E0308]: mismatched types",
            "Example.java:12: error: cannot find symbol",
            "SyntaxError: invalid syntax",
            "undefined reference to symbol",
        }) {
            assertEquals("编译错误",
                BuildLogMetrics.summarize(output, true).category(),
                output);
        }
        assertEquals("网络配置校验失败",
            BuildLogMetrics.summarize("[worker-cause] network-policy",
                true).category());
        assertEquals("依赖源配置校验失败",
            BuildLogMetrics.summarize("无法核验依赖源，请检查 Worker 授权清单和代理。",
                true).category());
        assertEquals("验收配置校验失败",
            BuildLogMetrics.summarize("[worker-cause] acceptance-policy",
                true).category());
        assertEquals("系统库或头文件缺失",
            BuildLogMetrics.summarize("src/a.c:2:1: fatal error: foo.h: no such file",
                true).category());
    }

    @Test
    void requiresResourcePhaseAndWorkerEvidenceForDockerMemoryLimit() {
        String output =
            "Build example stage=resource-exhausted failed (CalledProcessError)\n[worker-cause] container-oom\n";
        BuildAttemptLogDetailDto log = new BuildAttemptLogDetailDto("attempt",
            output,
            Map.of(),
            Map.of(),
            false);
        assertEquals("构建容器内存超限",
            BuildLogMetrics.summarize(log,
                true,
                "resource-exhausted").category());
        assertNull(BuildLogMetrics.summarize(log, true, "custom-stage-1").category());
        assertNull(BuildLogMetrics.summarize("exit 137 OOMKilled=false",
                true).category());
    }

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

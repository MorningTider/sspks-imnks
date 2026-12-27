package com.morningtider.spk.build.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.build.component.BuildEnvironmentMonitor.Scheduling;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor.Worker;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerUsage;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.support.WorkerLease;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 资源新鲜度、身份及调度记录的独立性。
 */
class BuildEnvironmentMonitorTest {

    private static final String ACCOUNT = WorkerLease.LOCAL_ACCOUNT;
    private static final String HOST = "f".repeat(64);
    private static final Scheduling WAIT = new Scheduling("等待",
        0,
        2,
        0,
        4,
        0,
        0,
        2048,
        500,
        "任务额度");
    private static final Check READY = new Check(State.READY,
        200L,
        100L,
        null,
        null,
        new DockerUsage(DockerStatus.READY, HOST, 120L, 70L, 12L),
        sample(10));

    private static Resources sample(int cpu) {
        return new Resources(HOST,
            "macos",
            8,
            cpu,
            4096L,
            2048L,
            8192L,
            4,
            2048L,
            1024L,
            12,
            500L,
            250);
    }

    @Test
    void refreshesOnlySuppliedSamplesAndKeepsLastDecisionAndDockerAge() {
        BuildEnvironmentMonitor monitor = new BuildEnvironmentMonitor();
        assertNull(monitor.freshCheck(ACCOUNT));
        monitor.report(ACCOUNT, READY);
        monitor.observe(ACCOUNT, 20, BuildCapacity.LEGACY, "正在匹配", null);
        monitor.scheduling(ACCOUNT, WAIT);
        Long dockerTime = monitor.docker(ACCOUNT).checkedAt();
        monitor.active(ACCOUNT, "task", sample(40));
        Worker worker = monitor.workers().getFirst();
        assertEquals(ACCOUNT, worker.name());
        assertEquals(WAIT, worker.scheduling());
        assertEquals(40, worker.check().resources().cpuPercent());
        assertEquals(200L, worker.check().freeBytes());
        assertEquals(worker.check(), monitor.freshCheck(ACCOUNT));
        assertEquals(dockerTime, monitor.docker(ACCOUNT).checkedAt());
        monitor.active(ACCOUNT, "task");
        assertEquals(worker.checkedAt(),
            monitor.workers().getFirst().checkedAt());
        assertNull(monitor.freshCheck(ACCOUNT, Instant.now().plusSeconds(91)));
        monitor.report(ACCOUNT, new Check(State.READY, null, null, null, null));
        assertNull(monitor.workers().getFirst().check().resources());
        assertEquals(WAIT, monitor.workers().getFirst().scheduling());
    }

    @Test
    void mapsLeaseAccountOnlyForLocalExecution() {
        BuildEnvironmentMonitor monitor = new BuildEnvironmentMonitor();
        ReflectionTestUtils.setField(monitor, "localBuild", true);
        monitor.report("local", READY);
        monitor.scheduling(ACCOUNT, WAIT);
        monitor.observe(ACCOUNT, 20, BuildCapacity.LEGACY, "正在匹配", null);
        assertEquals(READY, monitor.freshCheck(ACCOUNT));
        assertEquals("local", monitor.workers().getFirst().name());
        assertEquals(WAIT, monitor.workers().getFirst().scheduling());
    }

    @Test
    void rejectsMalformationAndKeepsUnknownMeasurementsNull() {
        String sample = "{\"hostId\":\"" + HOST + "\",\"os\":\"linux\"";
        assertTrue(Resources.parse(sample + "}").valid());
        assertNull(Resources.parse(sample + "}").taskCpuMillis());
        assertNull(Resources.parse(null));
        for (String suffix : List.of(",\"dockerCpuPercent\":101}",
            ",\"cpuCores\":0}",
            ",\"taskCpuMillis\":-1}",
            ",\"memoryBytes\":20,\"availableBytes\":21}",
            ",\"cpuPercent\":3.5}",
            ",\"cpuPercent\":\"10\"}",
            ",\"taskMemoryBytes\":-1024}",
            ",\"privatePath\":\"invalid\"}",
            "}{}")) {
            assertThrows(BuildException.class, () ->
                Resources.parse(sample + suffix));
        }
        assertThrows(BuildException.class, () ->
            Resources.parse(sample.replace(HOST, "user-host") + "}"));
        assertThrows(BuildException.class, () ->
            Resources.parse(sample.replace("linux", "invalid") + "}"));
        assertThrows(BuildException.class, () ->
            Resources.parse(" ".repeat(2049)));
    }
}

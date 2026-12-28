package com.morningtider.spk.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.platform.dto.PlatformMonitorDto.Sample;
import com.morningtider.spk.storage.component.StorageMonitor;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 覆盖历史上限、缺测，以及目录异常下其他指标的可用性。
 */
class PlatformMonitorServiceTest {

    private final PlatformMonitorServiceImpl monitor =
        new PlatformMonitorServiceImpl();

    @Test
    void historyRetainsAtMostSixtyPointsFromTheLastHour() {
        Instant now = Instant.now();
        monitor.append(sample(now.minusSeconds(3601)));
        assertTrue(monitor.recent().samples().isEmpty());
        for (int i = 60; i >= 0; i--) {
            monitor.append(sample(now.minusSeconds(i)));
        }
        List<Sample> samples = monitor.recent().samples();
        assertEquals(60, samples.size());
        assertEquals(now.minusSeconds(59), samples.getFirst().sampledAt());
        assertEquals(now, samples.getLast().sampledAt());
        monitor.append(sample(now.minusSeconds(120)));
        assertEquals(1, monitor.recent().samples().size());
        assertEquals(60, samples.size());
    }

    private Sample sample(Instant time) {
        return new Sample(time,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    }

    @Test
    void validZeroDiffersFromUnavailableCpu() {
        assertEquals(0.0, PlatformMonitorServiceImpl.percent(0.0));
        assertEquals(12.5, PlatformMonitorServiceImpl.percent(0.125));
        assertEquals(100.0, PlatformMonitorServiceImpl.percent(1.0));
        assertNull(PlatformMonitorServiceImpl.percent(null));
        assertNull(PlatformMonitorServiceImpl.percent(-1.0));
        assertNull(PlatformMonitorServiceImpl.percent(1.1));
        assertNull(PlatformMonitorServiceImpl.percent(Double.NaN));
    }

    @Test
    void missingVolumeLeavesJvmMetricsAvailable(@TempDir Path root) {
        StorageMonitor storage = new StorageMonitor();
        ReflectionTestUtils.setField(storage,
            "storage",
            root.resolve("missing").toString());
        ReflectionTestUtils.setField(monitor, "storage", storage);
        monitor.sample();
        Sample latest = monitor.recent().samples().getLast();
        assertNull(latest.diskAvailableBytes());
        assertNull(latest.diskTotalBytes());
        assertNotNull(latest.heapUsedBytes());
        assertNotNull(latest.uptimeSeconds());
        assertNotNull(latest.threadCount());
    }
}

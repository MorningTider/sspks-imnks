package com.morningtider.spk.platform.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.PlatformMonitorDto.Memory;
import com.morningtider.spk.platform.dto.PlatformMonitorDto.Sample;
import com.morningtider.spk.platform.service.PlatformSettingsService;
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
            null,
            null);
    }

    @Test
    void macUsesTheWorkerPageFormulaAndKeepsOtherMeasurementsSeparate() {
        String vm = """
        Mach Virtual Memory Statistics: (page size of 16384 bytes)
        Pages free: 1.
        Pages inactive: 300.
        Pages speculative: 10.
        File-backed pages: 200.
        Pages stored in compressor: 639.
        Pages occupied by compressor: 47.
        """;
        Memory snapshot = PlatformMemory.mac(1024L * 16384,
            vm,
            "2",
            0L,
            1024L,
            256L);
        assertEquals(311L * 16384, snapshot.availableBytes());
        assertEquals(200L * 16384, snapshot.fileCacheBytes());
        assertEquals(47L * 16384, snapshot.compressedBytes());
        assertEquals(2, snapshot.pressureLevel());
        assertEquals(0L, snapshot.swapUsedBytes());
        assertEquals(256L, snapshot.workerReserveBytes());
        Memory incomplete = PlatformMemory.mac(1024L * 16384,
            vm.replace("inactive", "missing"),
            "3",
            null,
            null,
            null);
        assertNull(incomplete.availableBytes());
        assertNull(incomplete.pressureLevel());
        assertNull(incomplete.swapUsedBytes());
        assertNull(PlatformMemory.mac(1, vm, "", null, null, null).availableBytes());
    }

    @Test
    void linuxUsesKernelAvailabilityAndCapsTheContainerAgainstBothLimits() {
        String mem = """
        MemTotal: 16384 kB
        MemAvailable: 5120 kB
        Cached: 2048 kB
        SwapTotal: 1024 kB
        SwapFree: 768 kB
        """;
        String stalls = "some avg10=1.23 avg60=0.00 avg300=0.00 total=123";
        PlatformMemory host = PlatformMemory.linux(16384L * 1024,
            1024L,
            mem,
            stalls,
            null,
            null,
            256L);
        assertEquals(16383L * 1024, host.used());
        assertEquals(5120L * 1024, host.details().availableBytes());
        assertEquals(2048L * 1024, host.details().fileCacheBytes());
        assertEquals(256L * 1024, host.details().swapUsedBytes());
        assertEquals(1.23, host.details().stallPercent());
        PlatformMemory limited = PlatformMemory.linux(16384L * 1024,
            1024L,
            mem,
            stalls,
            4096L,
            4000L,
            256L);
        assertEquals(4096L, limited.total());
        assertEquals(96L, limited.details().availableBytes());
        assertNull(limited.details().workerReserveBytes());
        assertNull(limited.details().fileCacheBytes());
        assertNull(limited.details().stallPercent());
        assertNull(limited.details().swapUsedBytes());
        assertEquals(5120L * 1024,
            PlatformMemory.linux(8192L * 1024,
                8192L * 1024,
                mem,
                stalls,
                null,
                null,
                null)
                .details()
                .availableBytes());
        assertNull(PlatformMemory.linux(16384L * 1024,
                0L,
                mem.replace("MemAvailable", "Other"),
                "",
                null,
                null,
                null)
                .details()
                .availableBytes());
        assertEquals(0L,
            PlatformMemory.linux(16384L * 1024,
                0L,
                mem,
                stalls,
                2048L,
                4096L,
                null)
                .details()
                .availableBytes());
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
        PlatformSettingsService policy = org.mockito.Mockito.mock(PlatformSettingsService.class);
        org.mockito.Mockito.when(policy.automation()).thenReturn(AutomationSettings.defaults());
        ReflectionTestUtils.setField(monitor, "settings", policy);
        monitor.sample();
        Sample latest = monitor.recent().samples().getLast();
        assertNull(latest.diskAvailableBytes());
        assertNull(latest.diskTotalBytes());
        assertNotNull(latest.heapUsedBytes());
        assertNotNull(latest.uptimeSeconds());
        assertNotNull(latest.threadCount());
    }
}

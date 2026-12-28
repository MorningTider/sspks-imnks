package com.morningtider.spk.platform.service.impl;

import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.PlatformMonitorDto;
import com.morningtider.spk.platform.dto.PlatformMonitorDto.Sample;
import com.morningtider.spk.platform.service.PlatformMonitorService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.storage.component.StorageMonitor;
import com.morningtider.spk.storage.component.StorageMonitor.Volume;
import com.sun.management.OperatingSystemMXBean;
import jakarta.annotation.Resource;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 服务就绪后定时采样。每个进程只保留一小时数据，采集期间管理员仍能读取上次结果。
 */
@Service
public class PlatformMonitorServiceImpl implements PlatformMonitorService {

    private static final int INTERVAL_SECONDS = 60;
    private static final Duration HISTORY = Duration.ofHours(1);
    private static final long LIMIT = HISTORY.toSeconds() / INTERVAL_SECONDS;

    private final Deque<Sample> samples = new ArrayDeque<>();

    @Resource
    private StorageMonitor storage;

    @Resource
    private PlatformSettingsService settings;

    private Long reserve() {
        try {
            AutomationSettings policy = settings.automation();
            return policy.resourceScheduling()
                ? policy.memoryHeadroomMiB() * 1024L * 1024L
                : null;
        } catch (org.springframework.dao.DataAccessException
            | IllegalStateException unavailable) {
            return null;
        }
    }

    /**
     * 首次采样等制品目录初始化完毕，后续采样使用平台现有调度器。
     */
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(initialDelay = INTERVAL_SECONDS,
        fixedDelay = INTERVAL_SECONDS,
        timeUnit = TimeUnit.SECONDS)
    public void sample() {
        Instant now = Instant.now();
        OperatingSystemMXBean system =
            ManagementFactory.getOperatingSystemMXBean() instanceof
                OperatingSystemMXBean bean
                ? bean
                : null;
        Long total = system == null ? null : read(system::getTotalMemorySize);
        Long free = system == null ? null : read(system::getFreeMemorySize);
        PlatformMemory memory = PlatformMemory.read(total,
            free,
            system == null ? null : read(system::getTotalSwapSpaceSize),
            system == null ? null : read(system::getFreeSwapSpaceSize),
            reserve());
        MemoryUsage heap = read(() ->
            ManagementFactory.getMemoryMXBean().getHeapMemoryUsage());
        Volume disk = read(() -> storage.artifactVolume(0));
        append(new Sample(now,
                system == null ? null : percent(read(system::getCpuLoad)),
                Runtime.getRuntime().availableProcessors(),
                memory.used(),
                memory.total(),
                disk == null ? null : disk.freeBytes(),
                disk == null ? null : disk.totalBytes(),
                system == null
                    ? null
                    : percent(read(system::getProcessCpuLoad)),
                heap == null ? null : heap.getUsed(),
                heap == null || heap.getMax() < 0 ? null : heap.getMax(),
                read(() ->
                    ManagementFactory.getThreadMXBean().getThreadCount()),
                read(() ->
                        ManagementFactory.getRuntimeMXBean().getUptime() / 1000),
                memory.details()));
    }

    private static <T> T read(Supplier<T> metric) {
        try {
            return metric.get();
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // 运行环境可能只允许读取部分指标。
            return null;
        }
    }

    static Double percent(Double ratio) {
        return ratio != null && ratio >= 0 && ratio <= 1 ? ratio * 100 : null;
    }

    synchronized void append(Sample sample) {
        if (!samples.isEmpty() &&
            !sample.sampledAt().isAfter(samples.getLast().sampledAt())) {
            samples.clear();
        }
        samples.addLast(sample);
        while (samples.size() > LIMIT) {
            samples.removeFirst();
        }
    }

    /**
     * 调度暂停时也按实际采样时间剔除过期记录。
     *
     * @return 与下一轮采样隔离的快照
     */
    @Override
    public synchronized PlatformMonitorDto recent() {
        Instant cutoff = Instant.now().minus(HISTORY);
        while (!samples.isEmpty() &&
            samples.getFirst().sampledAt().isBefore(cutoff)) {
            samples.removeFirst();
        }
        return new PlatformMonitorDto(INTERVAL_SECONDS, List.copyOf(samples));
    }
}

package com.morningtider.spk.channel.scheduling;

import com.morningtider.spk.channel.service.ReleaseChannelService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 在独立工作线程复核已授权灰度批次，避免制品复验阻塞平台定时器。
 */
@Component
public class ReleaseGuardScheduler {

    @Resource
    private ReleaseChannelService releases;

    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    /**
     * 同一实例仅允许一个检查运行。
     */
    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    public void poll() {
        if (!running.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                releases.guardReleases();
            } finally {
                running.set(false);
            }
        });
    }

    /**
     * 停止接收新的巡检。
     */
    @PreDestroy
    public void close() {
        worker.shutdownNow();
    }
}

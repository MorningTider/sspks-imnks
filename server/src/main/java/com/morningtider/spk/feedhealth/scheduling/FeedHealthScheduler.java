package com.morningtider.spk.feedhealth.scheduling;

import com.morningtider.spk.feedhealth.service.FeedHealthService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每分钟选择一批到期来源，单线程顺序执行以免阻塞其他平台任务。
 */
@Component
public class FeedHealthScheduler {

    @Resource
    private FeedHealthService health;

    private final AtomicBoolean busy = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    /**
     * 上一轮尚未结束时跳过本轮。
     */
    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    public void poll() {
        if (busy.compareAndSet(false, true)) {
            worker.execute(() -> {
                try {
                    health.runDue();
                } finally {
                    busy.set(false);
                }
            });
        }
    }

    /**
     * 应用停止后不再发出新的巡检请求。
     */
    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }
}

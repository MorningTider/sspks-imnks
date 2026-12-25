package com.morningtider.spk.acceptance.scheduling;

import com.morningtider.spk.acceptance.component.AcceptanceAlerts;
import com.morningtider.spk.acceptance.component.AcceptanceQueue;
import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 单实例队列独立领取任务，不占用项目检测或流水线轮询线程。
 */
@Component
@Slf4j
@ConditionalOnProperty(name = "platform.upstream.workflow-runner.enabled",
    matchIfMissing = true)
public class AcceptanceRunner {

    private static final int CAPACITY = 4;
    private final ScheduledExecutorService executor =
        Executors.newScheduledThreadPool(CAPACITY + 1,
            Thread.ofPlatform().name("spk-acceptance-", 0).daemon().factory());
    private final AtomicInteger busy = new AtomicInteger();
    private boolean initialized;

    @Resource
    private AcceptanceAlerts alerts;

    @Resource
    private AcceptanceQueue queue;

    /**
     * 首次轮询先恢复中断的任务。
     */
    @PostConstruct
    public void start() {
        executor.scheduleWithFixedDelay(this::notifyFailures,
            10,
            20,
            TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::dispatch, 5, 3, TimeUnit.SECONDS);
    }

    private void notifyFailures() {
        try {
            alerts.report();
        } catch (RuntimeException failure) {
            log.warn("验收告警暂未入队，下轮重试 {}",
                failure.getClass().getSimpleName());
        }
    }

    private void dispatch() {
        try {
            if (!initialized) {
                queue.recover();
                initialized = true;
            }
            while (busy.get() < CAPACITY) {
                AcceptanceTaskDo row = queue.claim();
                if (row == null) return;
                busy.incrementAndGet();
                executor.execute(() -> {
                    try {
                        queue.execute(row);
                    } catch (RuntimeException failure) {
                        log.error("实机验收记录写入失败，保留设备锁等待复核 {}",
                            row.getId());
                    } finally {
                        busy.decrementAndGet();
                    }
                });
            }
        } catch (RuntimeException failure) {
            log.warn("实机验收队列暂不可用，下轮重试 {}",
                failure.getClass().getSimpleName());
        }
    }

    /**
     * 服务停止时禁止继续领取和授权。
     */
    @PreDestroy
    public void stop() {
        executor.shutdownNow();
    }
}

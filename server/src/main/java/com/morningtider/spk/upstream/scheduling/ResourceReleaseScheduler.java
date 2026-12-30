package com.morningtider.spk.upstream.scheduling;

import com.morningtider.spk.upstream.service.UpstreamResourceService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 独立串行检查到期的资源，避免大文件下载占用平台调度线程。 */
@Slf4j
@Component
public class ResourceReleaseScheduler {

    @Resource
    private UpstreamResourceService resources;

    private final AtomicBoolean active = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("spk-resource-releases").factory());

    /** 每分钟扫描一次到期记录，上一批仍在检查时不堆积任务。 */
    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void check() {
        if (!active.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                resources.checkDue(System.currentTimeMillis());
            } catch (RuntimeException failure) {
                log.warn("无法扫描到期资源，异常类型 {}",
                    failure.getClass().getSimpleName());
            } finally {
                active.set(false);
            }
        });
    }

    /** 停机时中止等待并释放检查线程。 */
    @PreDestroy
    public void stop() {
        executor.shutdownNow();
    }
}

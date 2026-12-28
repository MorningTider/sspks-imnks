package com.morningtider.spk.device.scheduling;

import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.mapper.DeviceMapper;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 只轮询已确认身份的设备。使用独立线程，SSH 超时不延迟平台其他计划。
 */
@Slf4j
@Component
public class DeviceSyncScheduler {

    @Resource
    private DeviceMapper records;

    @Resource
    private DeviceService devices;

    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

    /**
     * 扫描当前到期设备，上一轮仍在运行时不会堆积请求。
     */
    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void poll() {
        if (!running.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                for (String id : records.due(System.currentTimeMillis())) {
                    if (Thread.currentThread().isInterrupted()) return;
                    try {
                        devices.syncIfDue(id);
                    } catch (DeviceException e) {
                        log.warn("跳过设备同步，设备 {}，错误码 {}",
                            id,
                            e.getErrorCode());
                    }
                }
            } finally {
                running.set(false);
            }
        });
    }

    /**
     * 停机时取消采集。
     */
    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }
}

package com.morningtider.spk.device.component;

import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceResourceSampleDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 每台设备仅保存最近 60 次已采用的完整清单读数。事务回滚和未采用的上报不会更新趋势。
 */
@Component
public class DeviceResourceHistory {

    private static final int LIMIT = 60;
    private final Map<String, Series> history = new HashMap<>();

    /**
     * 仅在设备主记录成功换用该清单后发布。
     *
     * @param device 已采用清单的设备
     */
    public record Adopted(DeviceDto device) {}

    private record Identity(String source,
        String model,
        String fingerprint,
        String host,
        String fallbackHost,
        int port) {}

    private record Series(Identity identity,
        Deque<DeviceResourceSampleDto> points) {}

    /**
     * SSH 独立写入后直接记录，Agent 在采用事务提交后记录。
     *
     * @param event 已采用的完整清单
     */
    @TransactionalEventListener(fallbackExecution = true)
    public synchronized void adopted(Adopted event) {
        DeviceDto device = event.device();
        Identity key = identity(device);
        Series series = history.get(device.id());
        if (series != null &&
            series.points().getLast().sampledAt() > device.lastSyncAt()) return;
        if (series == null || !series.identity().equals(key)) {
            if (device.snapshot().resources() == null) {
                history.remove(device.id());
                return;
            }
            series = new Series(key, new ArrayDeque<>());
            history.put(device.id(), series);
        } else if (series.points().getLast().sampledAt() == device.lastSyncAt()) {
            series.points().removeLast();
        }
        series.points().addLast(sample(device));
        if (series.points().size() > LIMIT) series.points().removeFirst();
    }

    /**
     * 编辑、停用或移除设备后丢弃原连接上的历史。
     *
     * @param event 原设备连接
     */
    @TransactionalEventListener(fallbackExecution = true)
    public synchronized void changed(DeviceConnectionChanged event) {
        history.remove(event.id());
    }

    /**
     * 解绑已采用的 Agent 后清空其趋势，不影响 SSH 清单。
     *
     * @param event 被撤销的采集端
     */
    @TransactionalEventListener(fallbackExecution = true)
    public synchronized void revoked(DeviceAgentRevoked event) {
        Series series = history.get(event.id());
        if (series != null && "AGENT".equals(series.identity().source())) history.remove(event.id());
    }

    /**
     * 只返回与本次设备详情相符的快照，重启后从已采用的最新读数重新开始。
     *
     * @param device 当前设备详情
     * @return 从早到晚的历史，不触发采集
     */
    public synchronized List<DeviceResourceSampleDto> recent(DeviceDto device) {
        if (!device.enabled() ||
            device.snapshot() == null ||
            device.lastSyncAt() == null ||
            device.lastAttemptAt() == null) return List.of();
        Series series = history.get(device.id());
        DeviceResourceSampleDto latest = sample(device);
        if (series != null &&
            series.identity().equals(identity(device)) &&
            series.points().getLast().equals(latest)) {
            return List.copyOf(series.points());
        }
        return latest.resources() == null ? List.of() : List.of(latest);
    }

    private Identity identity(DeviceDto device) {
        DeviceSnapshotDto snapshot = device.snapshot();
        return new Identity(snapshot.source(),
            snapshot.model(),
            device.fingerprint(),
            device.host(),
            device.fallbackHost(),
            device.port());
    }

    private DeviceResourceSampleDto sample(DeviceDto device) {
        return new DeviceResourceSampleDto(device.lastSyncAt(),
            device.snapshot().freeBytes(),
            device.snapshot().resources());
    }
}

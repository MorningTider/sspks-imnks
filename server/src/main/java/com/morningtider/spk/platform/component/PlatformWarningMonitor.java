package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.dto.OperationalWarning;
import com.morningtider.spk.platform.mapper.PlatformEventMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.Set;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 仅在问题出现及解除时产生事件，通道沿用平台事件的显式订阅。 */
@Component
public class PlatformWarningMonitor {

    @Resource
    private PlatformEventMapper history;

    @Resource
    private PlatformEventService events;

    @Resource
    private PlatformSettingsService settings;

    /** 告警和投递任务共享事务，读取失败时保持上一次状态。 */
    @Scheduled(fixedDelayString = "${SPK_WARNING_POLL_MS:60000}",
        initialDelayString = "${SPK_WARNING_POLL_MS:60000}")
    @Transactional
    public void check() {
        Set<String> active = new HashSet<>(history.activeWarnings());
        Set<String> seen = new HashSet<>();
        for (OperationalWarning warning : settings.warnings()) {
            String key = warning.kind() + "/" + warning.project();
            if (seen.add(key) && !active.remove(key)) events.record("OPERATIONS",
                key,
                "ALERT_OPEN",
                null);
        }
        for (String key : active)
            events.record("OPERATIONS", key, "ALERT_RESOLVED", null);
    }
}

package com.morningtider.spk.source.scheduling;

import com.morningtider.spk.source.service.ExternalSourceSyncService;
import jakarta.annotation.Resource;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * 轮询已启用的第三方源发现计划。
 */
@Component
public class ExternalSourceSyncScheduler {

    @Resource
    private ExternalSourceSyncService sync;

    /**
     * 依次查询本轮到期的套件源。
     */
    public void discover() {
        sync.runDue(Instant.now().toEpochMilli());
    }
}

package com.morningtider.spk.repository.scheduling;

import com.morningtider.spk.repository.service.RepositoryRetentionService;
import jakarta.annotation.Resource;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每分钟检查管理员设置的下次清理时间，持久化领取避免重启后重复执行。
 */
@Component
public class RepositoryRetentionScheduler {

    @Resource
    private RepositoryRetentionService retention;

    /**
     * 检查是否有已到期的清理任务。
     */
    @Scheduled(cron = "0 * * * * *")
    public void check() {
        retention.runDue(Instant.now());
    }
}

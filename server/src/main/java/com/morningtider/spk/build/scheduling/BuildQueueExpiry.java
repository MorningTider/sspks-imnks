package com.morningtider.spk.build.scheduling;

import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.Resource;
import java.time.Duration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 独立于 Worker 上线状态回收过期任务，领取前使用相同判定。 */
@Component
public class BuildQueueExpiry {

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private PlatformSettingsService settings;

    /** 在 Worker 不可用时也能结束等待。 */
    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    @Transactional
    public void sweep() {
        if (expire(System.currentTimeMillis()) > 0) tasks.pruneLiveOutput();
    }

    /**
     * 按服务器时钟在同一写事务内检查队列和执行租约。
     *
     * @param now 当前 Unix 毫秒时间
     * @return 本次结束的任务数
     */
    public int expire(long now) {
        long cutoff =
            now -
            Duration.ofMinutes(settings.automation().queueMinutes()).toMillis();
        return tasks.expireTasks(now, cutoff);
    }
}

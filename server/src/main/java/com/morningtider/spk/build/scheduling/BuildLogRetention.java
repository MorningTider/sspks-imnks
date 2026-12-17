package com.morningtider.spk.build.scheduling;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 按构建尝试结束时间清理过期的日志预览和归档。
 */
@Slf4j
@Component
public class BuildLogRetention {

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private PlatformSettingsService policyService;

    @Value("${SPK_BUILD_LOG_RETENTION_DAYS:30}")
    private int retentionDays;

    /**
     * 在启动时校验日志保留期。
     *
     * @throws BuildException 保留天数超出支持范围
     */
    @PostConstruct
    public void validateRetention() {
        if (retentionDays < 1 || retentionDays > 3650) {
            throw new BuildException(BuildErrorCode.BUILD_LOG_RETENTION_INVALID);
        }
    }

    /**
     * 清理一批已达到保留期的构建日志。
     */
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
    public void expire() {
        Integer days = policyService.automation().runtime().logDays();
        String cutoff = Instant.now()
            .minus(days == null ? retentionDays : days, ChronoUnit.DAYS)
            .toString();
        int expired = tasks.expireLogs(cutoff);
        if (expired > 0) {
            log.info("清理过期构建日志 {} 份", expired);
        }
    }
}

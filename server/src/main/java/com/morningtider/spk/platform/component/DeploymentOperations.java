package com.morningtider.spk.platform.component;

import com.morningtider.spk.platform.dto.OperationsPolicy;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;

/**
 * 集中读取部署提供的初始值和授权上限。配置页和运行路径共用同一份基线。
 */
@Component
public class DeploymentOperations {

    @Value("${SPK_TOOLCHAIN_CACHE_MINUTES:15}")
    private int cacheMinutes;

    @Value("${SPK_TOOLCHAIN_OFFLINE_HOURS:24}")
    private int offlineHours;

    @Value("${SPK_TOOLCHAIN_PUBLIC_ENABLED:true}")
    private boolean publicEnabled;

    @Value("${SPK_SYNOLOGY_DEPENDENCIES_ENABLED:true}")
    private boolean synologyEnabled;

    @Value("${SPK_BUILD_IMAGE_ARCHIVE_BYTES:1073741824}")
    private long imageBytes;

    @Value("${SPK_BUILD_DEPENDENCY_UPLOAD_BYTES:536870912}")
    private long dependencyBytes;

    @Value("${SPK_WARNING_POLL_MS:60000}")
    private String warningDelay;

    @Value("${SPK_WEBHOOK_POLL_MS:30000}")
    private String webhookDelay;

    private OperationsPolicy limits;

    // 离线恢复环境只启动 Spring MVC，显式解析毫秒数和历史部署中的时长表达式。
    @PostConstruct
    void load() {
        limits = new OperationsPolicy(Math.clamp(cacheMinutes, 1, 1440),
            Math.clamp(offlineHours, 0, 168),
            publicEnabled,
            synologyEnabled,
            imageBytes,
            dependencyBytes,
            DurationStyle.detectAndParse(warningDelay).toMillis(),
            DurationStyle.detectAndParse(webhookDelay).toMillis());
    }

    /**
     * 按原目录策略将缓存部署值限定在支持范围内。
     *
     * @return 未应用页面覆盖值的部署基线
     */
    public OperationsPolicy limits() {
        return limits;
    }
}

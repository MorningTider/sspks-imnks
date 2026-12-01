package com.morningtider.spk.upstream.scheduling;

import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 按平台配置定期检查已保存的上游项目，并记录成功结果。
 */
@Slf4j
@Component
@EnableScheduling
public class UpstreamCheckScheduler {

    @Resource
    private UpstreamProjectService projects;

    /**
     * 顺序检查上游项目，遇到共享 GitHub 请求额度用尽时结束本轮。
     */
    @Scheduled(
        cron = "${platform.upstream.check-cron}",
        zone = "${platform.upstream.check-zone}"
    )
    public void checkProjects() {
        for (UpstreamProjectDto project : projects.list()) {
            try {
                UpstreamCheckDto result = projects.check(project.id());
                if (!"UNCHANGED".equals(result.change())) {
                    log.info(
                        "上游项目 {} 检测状态 {}",
                        project.id(),
                        result.change()
                    );
                }
            } catch (ServiceException exception) {
                String code = exception.getErrorCode();
                log.warn(
                    "上游项目 {} 定时检测失败，错误码 {}",
                    project.id(),
                    code
                );
                if (
                    PlatformErrorCode.UPSTREAM_RATE_LIMITED.getCode().equals(
                        code
                    )
                ) {
                    break;
                }
            }
        }
    }
}

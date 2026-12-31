package com.morningtider.spk.upstream.scheduling;

import com.morningtider.spk.build.service.BuildAutomationService;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.EnableScheduling;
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

    @Resource
    private UpstreamScheduleService upstreamScheduleService;

    @Resource
    private BuildAutomationService buildAutomation;

    @Resource
    private UpstreamWorkflowService workflows;

    /**
     * 按项目分组检查到期项目。GitHub 客户端负责按身份退避，其他项目仍可继续检查。
     */
    public void checkProjects() {
        ProjectChecks batch = new ProjectChecks();
        for (UpstreamProjectDto project : projects.list()) {
            batch.add(project.id(), () -> check(project));
        }
        batch.run();
    }

    private void check(UpstreamProjectDto project) {
        try {
            if (UpstreamCandidateDto.WORKSPACE.equals(project.source()) &&
                upstreamScheduleService
                    .schedule(project.id())
                    .intervalMinutes() > 0) {
                return;
            }
            long scheduledAt = Instant.now().toEpochMilli();
            if (!upstreamScheduleService.claim(project.id(), scheduledAt)) return;
            if (workflows.checkPlatformSchedule(project.id(), scheduledAt)) return;
            UpstreamCheckDto result = projects.check(project.id());
            if (result.candidate().commitSha() != null &&
                !workflows.enqueueScheduled(project.id(), result)) {
                buildAutomation.queue(project.id(), result);
            }
            if (!"UNCHANGED".equals(result.change())) {
                log.info("上游项目 {} 检测状态 {}",
                    project.id(),
                    result.change());
            }
        } catch (ServiceException exception) {
            String code = exception.getErrorCode();
            log.warn("上游项目 {} 定时检测失败，错误码 {}", project.id(), code);
        } catch (RuntimeException exception) {
            log.warn("上游项目 {} 定时检测异常，类型 {}",
                project.id(),
                exception.getClass().getSimpleName());
        }
    }
}

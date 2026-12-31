package com.morningtider.spk.upstream.scheduling;

import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import com.morningtider.spk.upstream.service.WorkflowOnboardingService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 使用独立线程处理耗时的更新步骤，避免阻塞项目版本检测。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "platform.upstream.workflow-runner.enabled",
    matchIfMissing = true)
public class UpstreamWorkflowRunner {

    @Resource
    private UpstreamWorkflowService workflows;

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private WorkflowOnboardingService onboarding;

    private final ScheduledExecutorService executor =
        Executors.newScheduledThreadPool(6,
            Thread.ofPlatform()
                .name("spk-upstream-workflow-", 0)
                .daemon()
                .factory());

    /** 启动持久化更新队列的后台轮询。 */
    @PostConstruct
    public void start() {
        executor.scheduleWithFixedDelay(this::discover, 2, 2, TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::onboard, 2, 2, TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::execute, 5, 3, TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::deliver, 5, 3, TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::dispatch, 5, 5, TimeUnit.SECONDS);
        executor.scheduleWithFixedDelay(this::dispatchCalendar,
            5,
            5,
            TimeUnit.SECONDS);
    }

    /** 应用停止时关闭流程执行线程。 */
    @PreDestroy
    public void stop() {
        executor.shutdownNow();
    }

    private void dispatch() {
        try {
            workflows.dispatchWorkspaceSchedules(System.currentTimeMillis());
        } catch (RuntimeException failure) {
            log.warn("无法触发周期流水线（{}）",
                failure.getClass().getSimpleName());
        }
    }

    private void dispatchCalendar() {
        try {
            workflows.dispatchCalendarSchedules(System.currentTimeMillis());
        } catch (RuntimeException failure) {
            log.warn("无法触发日历调度（{}）",
                failure.getClass().getSimpleName());
        }
    }

    private void deliver() {
        try {
            notifications.deliverNext();
        } catch (RuntimeException failure) {
            log.warn("无法处理流水线通知队列（{}）",
                failure.getClass().getSimpleName());
        }
    }

    private void discover() {
        try {
            onboarding.discoverNext();
        } catch (RuntimeException failure) {
            log.warn("无法处理接入识别队列（{}）",
                failure.getClass().getSimpleName());
        }
    }

    private void onboard() {
        try {
            onboarding.applyNext();
        } catch (RuntimeException failure) {
            log.warn("无法处理后台接入队列（{}）",
                failure.getClass().getSimpleName());
        }
    }

    private void execute() {
        try {
            workflows.executeNext();
        } catch (RuntimeException failure) {
            log.warn("无法处理更新流水线队列（{}）",
                failure.getClass().getSimpleName());
        }
    }
}

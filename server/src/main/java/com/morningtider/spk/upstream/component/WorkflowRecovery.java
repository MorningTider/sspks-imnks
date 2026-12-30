package com.morningtider.spk.upstream.component;

import com.morningtider.spk.build.component.BuildFailureDiagnosis;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.platform.dto.AutomationSettings;
import java.time.Duration;

/**
 * 仅补试可以证明尚未执行用户命令的失败，不回放发布、脚本和通知。
 */
public final class WorkflowRecovery {

    private WorkflowRecovery() {}

    /**
     * 按任务快照及重试预算判断本轮是否允许补试。
     *
     * @param task 任务快照
     * @param expiredInQueue 当前尝试是否未被领取即已超时
     * @param recoveries 原运行已使用的调度补试次数
     * @param completedAt 上次完成时间
     * @param now 当前毫秒时间
     * @param policy 调度策略
     * @return 跳过原因，允许重试时返回空值
     */
    public static String skipReason(BuildTaskDto task,
        boolean expiredInQueue,
        int recoveries,
        Long completedAt,
        long now,
        AutomationSettings policy) {
        if ("FAILED".equals(task.state()) &&
            "fetch-source".equals(task.failureStage())) {
            return "未能确认源码获取失败属于临时传输中断，请检查构建日志。";
        }
        boolean transientPreparation =
            "FAILED".equals(task.state()) &&
            BuildFailureDiagnosis.transientPreparation(task.failureStage());
        if (!transientPreparation &&
            (!"TIMED_OUT".equals(task.state()) || !expiredInQueue)) {
            return "上次失败不属于执行命令前的临时传输故障或领取前排队超时，请检查失败节点后手动重试。";
        }
        if (policy.scheduleRetries() == 0) return "调度自动补试已关闭。";
        if (recoveries >= policy.scheduleRetries()) {
            return ("已达同版本自动补试上限（" +
                policy.scheduleRetries() +
                " 次），请检查原运行。");
        }
        if (completedAt == null) return "缺少上次失败结束时间，不自动补试。";
        if (now - completedAt <
            Duration.ofMinutes(policy.retryMinutes()).toMillis()) {
            return ("距上次失败不足 " +
                policy.retryMinutes() +
                " 分钟，等待下次定时检查。");
        }
        return null;
    }
}

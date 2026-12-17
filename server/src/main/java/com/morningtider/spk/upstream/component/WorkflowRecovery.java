package com.morningtider.spk.upstream.component;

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
     * @param attempts 节点已执行次数，含首次执行
     * @param completedAt 上次完成时间
     * @param now 当前毫秒时间
     * @param policy 调度策略
     * @return 跳过原因，允许重试时返回空值
     */
    public static String skipReason(BuildTaskDto task,
        boolean expiredInQueue,
        int attempts,
        Long completedAt,
        long now,
        AutomationSettings policy) {
        if ("FAILED".equals(task.state()) &&
            "fetch-source".equals(task.failureStage())) {
            return "未能确认源码获取失败属于临时传输中断，请检查构建日志。";
        }
        boolean transientSource =
            "FAILED".equals(task.state()) &&
            "source-transient".equals(task.failureStage());
        if (!transientSource &&
            (!"TIMED_OUT".equals(task.state()) || !expiredInQueue)) {
            return "上次失败不适合自动补试，请查看失败节点。";
        }
        if (attempts < 1 || attempts > policy.scheduleRetries()) return "已达同版本自动补试上限。";
        if (completedAt == null ||
            now - completedAt <
                Duration.ofMinutes(policy.retryMinutes()).toMillis()) {
            return "尚未到达失败补试间隔。";
        }
        return null;
    }
}

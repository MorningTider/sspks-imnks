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
     * 判断失败类型能否进入补试审核。保留 Worker 阶段和队列证据作为唯一判断依据。
     *
     * @param task 构建任务
     * @param unstarted 是否已确认失联或资源不足时尚未放行执行
     * @return 禁止补试的原因，通过时为空
     */
    public static String blocked(BuildTaskDto task, boolean unstarted) {
        if ("TIMED_OUT".equals(task.state())) return unstarted
            ? null
            : "执行已放行、已到任务硬时限或缺少未执行证明，不自动补试。请检查已执行步骤和超时设置。";
        if ("FAILED".equals(task.state()) &&
            "resource-exhausted".equals(task.failureStage())) {
            return unstarted
                ? null
                : "无法确认资源耗尽前未执行项目命令，不自动补试。请核对实际资源用量和已执行的步骤。";
        }
        if ("FAILED".equals(task.state()) &&
            BuildFailureDiagnosis.transientPreparation(task.failureStage())) return null;
        if ("fetch-source".equals(task.failureStage())) return "未能确认源码获取失败属于临时传输中断，不自动补试，请检查构建日志。";
        return "不自动补试。请先处理失败原因，确认已执行步骤的影响后再手动重试。";
    }

    /**
     * 计算当前间隔策略下允许补试的时间，不代表下次调度时刻。
     *
     * @param completedAt 上次完成时间
     * @param policy 调度策略
     * @return 最早允许补试时间
     */
    public static long earliest(long completedAt, AutomationSettings policy) {
        return (completedAt + Duration.ofMinutes(policy.retryMinutes()).toMillis());
    }

    /**
     * 按任务快照及重试预算判断本轮是否允许补试。
     *
     * @param task 任务快照
     * @param unstarted 是否已确认失联或资源不足时尚未放行执行
     * @param recoveries 原运行已使用的调度补试次数
     * @param completedAt 上次完成时间
     * @param now 当前毫秒时间
     * @param policy 调度策略
     * @return 跳过原因，允许重试时返回空值
     */
    public static String skipReason(BuildTaskDto task,
        boolean unstarted,
        int recoveries,
        Long completedAt,
        long now,
        AutomationSettings policy) {
        String blocked = blocked(task, unstarted);
        if (blocked != null) return blocked;
        if (policy.scheduleRetries() == 0) return "调度自动补试已关闭。";
        if (recoveries >= policy.scheduleRetries()) {
            return ("已达同版本自动补试上限（" +
                policy.scheduleRetries() +
                " 次），请检查原运行。");
        }
        if (completedAt == null) return "缺少上次失败结束时间，不自动补试。";
        if (now < earliest(completedAt, policy)) {
            return ("距上次失败不足 " +
                policy.retryMinutes() +
                " 分钟，等待下次定时检查。");
        }
        return null;
    }
}

package com.morningtider.spk.build.dto;

/**
 * 失败节点的调度补试说明。最早检查时间只反映间隔限制，不承诺入队。
 *
 * @param message 当前阻止补试的原因或下一次检查的条件
 * @param used 已使用的调度次数，不含首跑和手动重试
 * @param limit 当前平台配置的调度补试上限
 * @param earliestAt 允许再次检查的最早时间，条件不足时为空
 */
public record BuildRecoveryDto(String message,
    Integer used,
    Integer limit,
    Long earliestAt) {
    /** 当前任务不满足自动补试条件。 */
    public static BuildRecoveryDto stopped(String message) {
        return new BuildRecoveryDto(message, null, null, null);
    }
}

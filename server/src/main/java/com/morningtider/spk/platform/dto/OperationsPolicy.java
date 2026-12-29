package com.morningtider.spk.platform.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.Objects;

/**
 * 管理员可覆盖的目录、归档与巡检参数。每个空字段单独继承当前部署值。
 *
 * @param toolchainCacheMinutes 在线核验后视为新鲜的分钟数
 * @param toolchainOfflineHours 从核验时刻算起的离线复用小时数，零关闭过期复用
 * @param toolchainPublicEnabled 允许平台查询公开工具版本
 * @param synologyDependenciesEnabled 允许公开的群晖运行依赖查询
 * @param imageArchiveBytes Docker 镜像归档单文件上限
 * @param dependencyUploadBytes 依赖及应用归档单文件上限
 * @param warningPollMs 告警巡检间隔毫秒数
 * @param webhookPollMs 平台通知队列巡检间隔毫秒数
 */
public record OperationsPolicy(@Min(1) @Max(1440) Integer toolchainCacheMinutes,
    @Min(0) @Max(168) Integer toolchainOfflineHours,
    Boolean toolchainPublicEnabled,
    Boolean synologyDependenciesEnabled,
    @Min(1) Long imageArchiveBytes,
    @Min(1) Long dependencyUploadBytes,
    @Min(5000) @Max(3600000) Long warningPollMs,
    @Min(5000) @Max(3600000) Long webhookPollMs) {
    /** 未覆盖任何部署配置的历史修订。 */
    public static final OperationsPolicy INHERIT = new OperationsPolicy(null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);

    /**
     * 按当前部署边界解析有效值。降低部署限额或撤销授权后，旧修订不能继续扩大权限。
     *
     * @param limits 完整的部署配置
     * @return 无空字段的有效设置
     */
    public OperationsPolicy effective(OperationsPolicy limits) {
        return new OperationsPolicy(Objects.requireNonNullElse(toolchainCacheMinutes,
                limits.toolchainCacheMinutes),
            Objects.requireNonNullElse(toolchainOfflineHours,
                limits.toolchainOfflineHours),
            limits.toolchainPublicEnabled &&
                !Boolean.FALSE.equals(toolchainPublicEnabled),
            limits.synologyDependenciesEnabled &&
                !Boolean.FALSE.equals(synologyDependenciesEnabled),
            imageArchiveBytes == null
                ? limits.imageArchiveBytes
                : Math.min(imageArchiveBytes, limits.imageArchiveBytes),
            dependencyUploadBytes == null
                ? limits.dependencyUploadBytes
                : Math.min(dependencyUploadBytes, limits.dependencyUploadBytes),
            Objects.requireNonNullElse(warningPollMs, limits.warningPollMs),
            Objects.requireNonNullElse(webhookPollMs, limits.webhookPollMs));
    }

    /**
     * 旧修订中因重新部署被收紧的字段仍可原样保留，修改时按当前边界检查。
     *
     * @param limits 当前部署配置
     * @param previous 原修订
     * @return 是否只在部署允许的范围内修改
     */
    public boolean permitted(OperationsPolicy limits,
        OperationsPolicy previous) {
        return ((!Boolean.TRUE.equals(toolchainPublicEnabled) ||
                limits.toolchainPublicEnabled ||
                Boolean.TRUE.equals(previous.toolchainPublicEnabled)) &&
            (!Boolean.TRUE.equals(synologyDependenciesEnabled) ||
                limits.synologyDependenciesEnabled ||
                Boolean.TRUE.equals(previous.synologyDependenciesEnabled)) &&
            (imageArchiveBytes == null ||
                imageArchiveBytes <= limits.imageArchiveBytes ||
                imageArchiveBytes.equals(previous.imageArchiveBytes)) &&
            (dependencyUploadBytes == null ||
                dependencyUploadBytes <= limits.dependencyUploadBytes ||
                dependencyUploadBytes.equals(previous.dependencyUploadBytes)));
    }
}

package com.morningtider.spk.acceptance.vo;

import com.morningtider.spk.acceptance.dto.AcceptancePolicy;
import com.morningtider.spk.acceptance.dto.AcceptanceStatus;
import com.morningtider.spk.acceptance.dto.AcceptanceTaskDto;
import java.util.List;

/**
 * 管理员查看的一次验收及各项检查。
 */
public record AcceptanceTaskVo(String id,
    String projectId,
    String runId,
    String nodeId,
    String artifactId,
    String packageId,
    String version,
    String sha256,
    String deviceId,
    String deviceName,
    String host,
    String model,
    String architecture,
    String dsmVersion,
    String installedVersion,
    String state,
    String message,
    String actor,
    long createdAt,
    Long authorizedAt,
    Long startedAt,
    Long completedAt,
    long deadline,
    long revision,
    AcceptancePolicy policy,
    List<AcceptanceStatus.Check> checks) {
    /**
     * 返回脱敏记录。
     *
     * @param task 验收任务
     * @return 展示内容
     */
    public static AcceptanceTaskVo from(AcceptanceTaskDto task) {
        return new AcceptanceTaskVo(task.id(),
            task.projectId(),
            task.runId(),
            task.nodeId(),
            task.artifactId(),
            task.packageId(),
            task.version(),
            task.sha256(),
            task.deviceId(),
            task.deviceName(),
            task.host(),
            task.model(),
            task.architecture(),
            task.dsmVersion(),
            task.installedVersion(),
            task.state(),
            task.message(),
            task.actor(),
            task.createdAt(),
            task.authorizedAt(),
            task.startedAt(),
            task.completedAt(),
            task.deadline(),
            task.revision(),
            task.policy(),
            task.checks());
    }

    /**
     * 管理员再次确认实际目标，密码只供当次认证。
     */
    public record Authorization(String password,
        Long revision,
        String host,
        String sha256) {
        @Override
        public String toString() {
            return "Authorization[redacted]";
        }
    }
}

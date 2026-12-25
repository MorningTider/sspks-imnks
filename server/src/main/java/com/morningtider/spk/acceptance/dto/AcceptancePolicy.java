package com.morningtider.spk.acceptance.dto;

import com.morningtider.spk.artifact.support.SpkVersion;
import java.util.List;

/**
 * 验收节点固定的设备范围、升级基线和只读检查项。
 * 只接受内置检查，不允许流水线提交任意远端命令。
 */
public record AcceptancePolicy(String deviceId,
    String groupName,
    String mode,
    String baseline,
    int timeoutSeconds,
    boolean restart,
    Integer healthPort,
    String healthPath,
    List<String> dataPaths,
    boolean checkMenu,
    boolean checkBackup) {
    /**
     * 判断目标、基线、样本与本机健康检查配置是否满足执行约束。
     *
     * @return 声明有效，仍需由本次任务核实实际目标和候选版本
     */
    public boolean valid() {
        if ((deviceId == null) == (groupName == null)) return false;
        String scope = deviceId == null ? groupName : deviceId;
        if (scope.isBlank() ||
            scope.length() > 128 ||
            scope.chars().anyMatch(Character::isISOControl)) return false;
        if (timeoutSeconds < 120 ||
            timeoutSeconds > 3600 ||
            (healthPort == null) != (healthPath == null) ||
            (healthPort != null &&
                (healthPort < 1 ||
                    healthPort > 65535 ||
                    !healthPath.matches("/[A-Za-z0-9_./~-]{0,199}") ||
                    healthPath.contains("//") ||
                    healthPath.contains("..")))) return false;
        if (dataPaths == null ||
            dataPaths.size() > 16 ||
            dataPaths.stream().distinct().count() != dataPaths.size()) return false;
        for (String path : dataPaths) {
            if (path == null ||
                path.isBlank() ||
                path.length() > 240 ||
                path.startsWith(".sspks-")) return false;
            for (String part : path.split("/", -1)) {
                if (!part.matches("[A-Za-z0-9_.-]+") ||
                    ".".equals(part) ||
                    "..".equals(part)) return false;
            }
        }
        if ("INSTALL".equals(mode)) return baseline == null;
        return ("UPGRADE".equals(mode) &&
            !dataPaths.isEmpty() &&
            baseline != null &&
            baseline.length() <= 128 &&
            SpkVersion.isNumeric(baseline));
    }
}

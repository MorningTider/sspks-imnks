package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 组包修订指定的数据快照范围与可选本地 HTTP 就绪检查。
 */
public record BuildUpgradePolicyDto(List<String> paths,
    Integer healthPort,
    String healthPath) {
    private static final Pattern PATH = Pattern.compile("(?:[A-Za-z0-9_][A-Za-z0-9_.-]*/)*(?:[A-Za-z0-9_][A-Za-z0-9_.-]*|\\*\\.[A-Za-z0-9_-]+)");

    /**
     * 只允许套件数据目录下的相对路径和本机 HTTP 路径。
     *
     * @throws BuildException 路径、匹配规则或检查端口不合法
     */
    public void validate() {
        if (paths == null ||
            paths.isEmpty() ||
            paths.size() > 32 ||
            paths
                .stream()
                .anyMatch(path ->
                        path == null ||
                        path.length() > 240 ||
                        !PATH.matcher(path).matches()) ||
            paths.stream().distinct().count() != paths.size() ||
            (healthPort == null
                ? healthPath != null
                : healthPort < 1 ||
                  healthPort > 65535 ||
                  healthPath == null ||
                  !healthPath.matches("/[A-Za-z0-9_./~-]{0,199}") ||
                  healthPath.startsWith("//"))) {
            throw new BuildException(BuildErrorCode.BUILD_UPGRADE_POLICY_INVALID);
        }
    }
}

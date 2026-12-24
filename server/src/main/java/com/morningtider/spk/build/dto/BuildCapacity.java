package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.dto.RuntimePolicy;

/** 本机进程和 HTTP Worker 共用领取前的额度检查。 */
public record BuildCapacity(int executionVersion,
    int buildLimit,
    int clientLimit,
    int builderLimit,
    String snapshotter,
    boolean controlledNetwork,
    String hostArchitecture,
    String targetPlatform) {
    /** 旧执行器不声明可用资源。 */
    public static final BuildCapacity LEGACY = new BuildCapacity(0,
        0,
        0,
        0,
        null,
        false,
        null,
        null);

    /** 记录模式名称，丢弃外部传入的任意文本。 */
    public BuildCapacity {
        targetPlatform = checkedTarget(hostArchitecture, targetPlatform);
        if (snapshotter != null && !snapshotter.matches("native|overlayfs|auto")) snapshotter = null;
    }

    /** 核验执行端声明的宿主架构和运行目标。旧执行端延用原目标。 */
    public static String checkedTarget(String hostArchitecture,
        String targetPlatform) {
        if (targetPlatform == null) targetPlatform = "linux/amd64";
        if (hostArchitecture != null &&
            !hostArchitecture.matches("x86_64|arm64")) {
            throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
        }
        if (!"linux/amd64".equals(targetPlatform) &&
            !("linux/arm64".equals(targetPlatform) &&
                "arm64".equals(hostArchitecture))) {
            throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
        }
        return targetPlatform;
    }

    /** 旧版只能领取未覆盖额度的任务。 */
    public boolean supports(RuntimePolicy runtime, int defaultSeconds) {
        if (executionVersion == 0) return (runtime.buildSeconds() == null &&
            runtime.clientGiB() == null &&
            runtime.builderGiB() == null &&
            runtime.builderCpus() == null &&
            runtime.builderPids() == null &&
            runtime.containerPids() == null);
        return (executionVersion == 1 &&
            runtime.budget(0, defaultSeconds).buildSeconds() <= buildLimit &&
            (runtime.builderGiB() == null ||
                runtime.builderGiB() <= builderLimit) &&
            (runtime.clientGiB() == null || runtime.clientGiB() <= clientLimit));
    }
}

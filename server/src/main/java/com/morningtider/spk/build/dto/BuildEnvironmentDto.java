package com.morningtider.spk.build.dto;

/**
 * 当前构建执行方式最近一次环境预检的状态。
 */
public record BuildEnvironmentDto(String executor,
    Check check,
    Long checkedAt,
    boolean stale) {
    /**
     * 执行端回报的有限诊断字段。空间数字只描述构建工作目录所处文件系统。
     */
    public record Check(State state, Long freeBytes, Long minimumFreeBytes) {
        /**
         * 验证空间数值和报告结果是否一致。
         *
         * @return 是否是可接受的预检结果
         */
        public boolean valid() {
            if (state == null) {
                return false;
            }
            if (freeBytes == null && minimumFreeBytes == null) {
                return state != State.DISK_LOW;
            }
            if (freeBytes == null ||
                minimumFreeBytes == null ||
                freeBytes < 0 ||
                minimumFreeBytes < 1) {
                return false;
            }
            return switch (state) {
                case READY -> freeBytes >= minimumFreeBytes;
                case DISK_LOW -> freeBytes < minimumFreeBytes;
                default -> false;
            };
        }
    }

    /**
     * 预检状态。只有 READY 允许执行端继续领取。
     */
    public enum State {
        READY,
        DISK_LOW,
        DOCKER_UNAVAILABLE,
        BUILD_TOOLS_UNAVAILABLE,
        DEPENDENCY_CACHE_UNAVAILABLE,
        WORKSPACE_UNAVAILABLE,
        INVALID_CONFIGURATION,
        ROOT_ACCOUNT,
        NO_RESPONSE,
    }
}

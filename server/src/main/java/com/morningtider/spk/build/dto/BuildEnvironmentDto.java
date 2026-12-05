package com.morningtider.spk.build.dto;

/**
 * 当前构建执行方式最近一次环境预检的状态。
 */
public record BuildEnvironmentDto(String executor,
    Check check,
    Long checkedAt,
    boolean stale) {
    /**
     * 执行端回报的工作目录空间和宿主可用内存。
     */
    public record Check(State state,
        Long freeBytes,
        Long minimumFreeBytes,
        Long availableMemoryBytes,
        Long minimumAvailableMemoryBytes) {
        /**
         * 验证资源数值和报告结果是否一致。
         *
         * @return 是否是可接受的预检结果
         */
        public boolean valid() {
            if (state == null ||
                !validMeasurement(freeBytes, minimumFreeBytes) ||
                !validMeasurement(availableMemoryBytes,
                    minimumAvailableMemoryBytes)) {
                return false;
            }
            boolean diskLow = freeBytes != null && freeBytes < minimumFreeBytes;
            boolean memoryLow =
                availableMemoryBytes != null &&
                availableMemoryBytes < minimumAvailableMemoryBytes;
            return switch (state) {
                case READY -> !diskLow && !memoryLow;
                case DISK_LOW -> diskLow && availableMemoryBytes == null;
                case MEMORY_LOW -> memoryLow && !diskLow;
                default -> freeBytes == null && availableMemoryBytes == null;
            };
        }

        private static boolean validMeasurement(Long available, Long minimum) {
            return ((available == null && minimum == null) ||
                (available != null &&
                    minimum != null &&
                    available >= 0 &&
                    minimum > 0));
        }
    }

    /**
     * 预检状态。只有 READY 允许执行端继续领取。
     */
    public enum State {
        READY,
        DISK_LOW,
        MEMORY_LOW,
        MEMORY_UNAVAILABLE,
        DOCKER_UNAVAILABLE,
        BUILD_TOOLS_UNAVAILABLE,
        DEPENDENCY_CACHE_UNAVAILABLE,
        WORKSPACE_UNAVAILABLE,
        INVALID_CONFIGURATION,
        ROOT_ACCOUNT,
        NO_RESPONSE,
    }
}

package com.morningtider.spk.build.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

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
        Long minimumAvailableMemoryBytes,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        DockerUsage docker) {
        /**
         * 兼容没有 Docker 统计的本机执行器和历史预检。
         */
        public Check(State state,
            Long freeBytes,
            Long minimumFreeBytes,
            Long availableMemoryBytes,
            Long minimumAvailableMemoryBytes) {
            this(state,
                freeBytes,
                minimumFreeBytes,
                availableMemoryBytes,
                minimumAvailableMemoryBytes,
                null);
        }

        /**
         * 验证资源数值和报告结果是否一致。
         *
         * @return 是否是可接受的预检结果
         */
        public boolean valid() {
            if (state == null ||
                (docker != null && !docker.valid()) ||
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

    /** 预检与 Docker 统计相互独立。DEFERRED 表示本轮未达到采集间隔。 */
    public enum DockerStatus {
        READY,
        DEFERRED,
        UNAVAILABLE,
        TIMEOUT,
        UNSUPPORTED,
    }

    /**
     * 引擎 ID 只接收摘要。已过期样本的时间不得由节点刷新。
     */
    public record DockerUsage(DockerStatus status,
        String engine,
        Long imageBytes,
        Long cacheBytes,
        Long reclaimableBytes) {
        private boolean valid() {
            if (status != DockerStatus.READY) {
                return (status != null &&
                    engine == null &&
                    imageBytes == null &&
                    cacheBytes == null &&
                    reclaimableBytes == null);
            }
            return (engine != null &&
                engine.matches("[a-f0-9]{64}") &&
                measured(imageBytes) &&
                measured(cacheBytes) &&
                (reclaimableBytes == null ||
                    (measured(reclaimableBytes) &&
                        reclaimableBytes <= cacheBytes)));
        }

        private static boolean measured(Long bytes) {
            return (bytes != null && bytes >= 0 && bytes <= 9_007_199_254_740_991L);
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

package com.morningtider.spk.build.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;

/**
 * 当前构建执行方式最近一次环境预检的状态。
 */
public record BuildEnvironmentDto(String executor,
    Check check,
    Long checkedAt,
    boolean stale) {
    private static final JsonMapper JSON = JsonMapper.builder()
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    /**
     * 执行进程自身的 CPU 和常驻内存。一个逻辑核满载为 100%，不含子进程和容器。
     */
    public record ProcessSample(Double cpuPercent, Long rssBytes) {
        /**
         * 忽略缺测、越界和不兼容的进程采样，预检和续租独立处理。
         *
         * @param value 仅包含 CPU 百分比和 RSS 字节数的 JSON
         * @return 有效读数，旧版或无有效数据时返回 null
         */
        public static ProcessSample parse(String value) {
            if (value == null || value.length() > 256) return null;
            try {
                ProcessSample sample = JSON.readValue(value,
                    ProcessSample.class);
                if (sample == null ||
                    (sample.cpuPercent == null && sample.rssBytes == null) ||
                    (sample.cpuPercent != null &&
                        !(sample.cpuPercent >= 0 &&
                            sample.cpuPercent <= 3_276_800)) ||
                    !Resources.bytes(sample.rssBytes, 0)) return null;
                return sample;
            } catch (JsonProcessingException ignored) {
                return null;
            }
        }
    }

    /**
     * 执行端回报的工作目录空间和宿主可用内存。
     */
    public record Check(State state,
        Long freeBytes,
        Long minimumFreeBytes,
        Long availableMemoryBytes,
        Long minimumAvailableMemoryBytes,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        DockerUsage docker,
        Resources resources) {
        /** 兼容只上报 Docker 存储统计的预检。 */
        public Check(State state,
            Long freeBytes,
            Long minimumFreeBytes,
            Long availableMemoryBytes,
            Long minimumAvailableMemoryBytes,
            DockerUsage docker) {
            this(state,
                freeBytes,
                minimumFreeBytes,
                availableMemoryBytes,
                minimumAvailableMemoryBytes,
                docker,
                null);
        }

        /**
         * 保留最近预检和磁盘统计，更新本次心跳的实时用量。
         *
         * @param sample 主机与当前任务的采样
         * @return 包含新采样的预检结果
         */
        public Check withResources(Resources sample) {
            return new Check(state,
                freeBytes,
                minimumFreeBytes,
                availableMemoryBytes,
                minimumAvailableMemoryBytes,
                docker,
                sample);
        }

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
                (resources != null && !resources.valid()) ||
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
     * 主机按摘要聚合。使用率按百分比计，任务 CPU 为毫核，无法观测的数值为空。
     */
    public record Resources(String hostId,
        String os,
        Integer cpuCores,
        Integer cpuPercent,
        Long memoryBytes,
        Long availableBytes,
        Long diskBytes,
        Integer dockerCores,
        Long dockerMemoryBytes,
        Long dockerUsedBytes,
        Integer dockerCpuPercent,
        Long taskMemoryBytes,
        Integer taskCpuMillis) {
        /**
         * 解析预检和心跳表单中的可选采样，拒绝未知字段和异常单位。
         *
         * @param value 资源 JSON，旧客户端省略
         * @return 已校验的资源采样
         * @throws BuildException 无法解析或资源数值越界
         */
        public static Resources parse(String value) {
            if (value == null) return null;
            if (value.length() > 2048) throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
            try {
                Resources result = JSON.readValue(value, Resources.class);
                if (result == null || !result.valid()) throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID);
                return result;
            } catch (JsonProcessingException exception) {
                throw new BuildException(BuildErrorCode.BUILD_ENVIRONMENT_REPORT_INVALID,
                    exception);
            }
        }

        /**
         * 只接收主机摘要和合法的资源规模，不接收主机名、进程或容器标识。
         *
         * @return 数值及其相互关系是否有效
         */
        public boolean valid() {
            return (hostId != null &&
                hostId.matches("[a-f0-9]{64}") &&
                ("macos".equals(os) || "linux".equals(os)) &&
                inRange(cpuCores, 1, 32768) &&
                inRange(dockerCores, 1, 32768) &&
                inRange(cpuPercent, 0, 100) &&
                inRange(dockerCpuPercent, 0, 100) &&
                inRange(taskCpuMillis, 0, 32768000) &&
                bytes(memoryBytes, 1) &&
                bytes(availableBytes, 0) &&
                bytes(diskBytes, 1) &&
                bytes(dockerMemoryBytes, 1) &&
                bytes(dockerUsedBytes, 0) &&
                bytes(taskMemoryBytes, 0) &&
                (availableBytes == null ||
                    memoryBytes == null ||
                    availableBytes <= memoryBytes));
        }

        private static boolean inRange(Integer value, int low, int high) {
            return value == null || (value >= low && value <= high);
        }

        private static boolean bytes(Long value, long low) {
            return (value == null ||
                (value >= low && value <= 9_007_199_254_740_991L));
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

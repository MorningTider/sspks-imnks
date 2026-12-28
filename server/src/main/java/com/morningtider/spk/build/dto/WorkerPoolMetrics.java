package com.morningtider.spk.build.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import java.util.HashSet;
import java.util.List;

/**
 * 限定主机管理器可上报的故障身份及资源回收统计，不接收异常堆栈、路径或命令。
 */
public record WorkerPoolMetrics(List<String> failed,
    long cleanupPending,
    long containersRemoved,
    long directoriesRemoved,
    long cacheBytesRemoved,
    long cacheHits,
    long cacheMisses,
    long cleanupErrors) {
    private static final JsonMapper JSON = JsonMapper.builder()
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    /**
     * 解析可选的主机健康报告，旧主机可以省略。
     *
     * @param input 主机表单的 metrics 字段
     * @return 通过格式与范围校验的采样
     */
    public static WorkerPoolMetrics parse(String input) {
        if (input == null) return null;
        if (input.length() <= 2048) {
            try {
                WorkerPoolMetrics metrics = JSON.readValue(input,
                    WorkerPoolMetrics.class);
                if (metrics != null && metrics.valid()) return metrics;
            } catch (JsonProcessingException ignored) {
                // 来自主机的原始字段不得回显到错误或日志。
            }
        }
        throw new BuildException(BuildErrorCode.BUILD_POOL_INVALID);
    }

    private boolean valid() {
        if (failed == null ||
            failed.size() > 16 ||
            new HashSet<>(failed).size() != failed.size()) return false;
        for (String name : failed) {
            if (name == null || !name.matches("wi-[0-9a-f]{20}")) return false;
        }
        for (long value : new long[] {
            cleanupPending,
            containersRemoved,
            directoriesRemoved,
            cacheBytesRemoved,
            cacheHits,
            cacheMisses,
            cleanupErrors,
        }) {
            if (value < 0 || value > 9_007_199_254_740_991L) return false;
        }
        return true;
    }
}

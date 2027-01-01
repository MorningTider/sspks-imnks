package com.morningtider.spk.upstream.exception;

import java.io.Serial;
import java.time.Instant;
import lombok.Getter;

/**
 * 仅标记上游查询的可恢复故障，供调度器决定最早补查时间。
 */
@Getter
public class UpstreamTransientException extends UpstreamException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Instant retryAfter;

    /**
     * 保留响应给出的等待时间，网络中断时使用平台退避策略。
     *
     * @param code 安全错误码
     * @param retryAfter 最早允许访问时间
     */
    public UpstreamTransientException(UpstreamErrorCode code,
        Instant retryAfter) {
        this(code, retryAfter, null);
    }

    /**
     * 在原始请求中断时保留诊断原因，调度记录只显示安全错误码和阶段名。
     *
     * @param code 安全错误码
     * @param retryAfter 最早允许访问时间
     * @param cause 传输或解析异常
     */
    public UpstreamTransientException(UpstreamErrorCode code,
        Instant retryAfter,
        Throwable cause) {
        super(code, cause);
        this.retryAfter = retryAfter;
    }
}

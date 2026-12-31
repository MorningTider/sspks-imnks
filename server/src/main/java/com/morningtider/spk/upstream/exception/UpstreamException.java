package com.morningtider.spk.upstream.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 上游版本模块可由统一异常处理器返回的业务异常。
 */
public class UpstreamException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    private String phase;

    /** 仅接受平台内部固定的操作名，禁止拼入上游响应与请求地址。 */
    public UpstreamException atPhase(String operation) {
        if (phase == null) phase = operation;
        return this;
    }

    /** 供调度记录展示查询阶段。 */
    public String getPhase() {
        return phase;
    }

    /**
     * 创建模块业务异常。
     *
     * @param code 模块错误码
     */
    public UpstreamException(UpstreamErrorCode code) {
        super(code);
    }

    /**
     * 创建模块业务异常并保留原因。
     *
     * @param code 模块错误码
     * @param cause 原始异常
     */
    public UpstreamException(UpstreamErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

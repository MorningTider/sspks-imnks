package com.morningtider.spk.feedhealth.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 巡检接口使用的固定错误提示，不传递上游响应正文。
 */
public class FeedHealthException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建巡检异常。
     *
     * @param code 公开错误码
     */
    public FeedHealthException(FeedHealthErrorCode code) {
        super(code);
    }

    /**
     * 创建带内部原因的巡检异常。
     *
     * @param code 公开错误码
     * @param cause 内部原因
     */
    public FeedHealthException(FeedHealthErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

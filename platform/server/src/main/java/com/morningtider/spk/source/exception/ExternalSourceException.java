package com.morningtider.spk.source.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 第三方套件源模块可由统一异常处理器返回的业务异常。
 */
public class ExternalSourceException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建模块业务异常。
     *
     * @param code 模块错误码
     */
    public ExternalSourceException(ExternalSourceErrorCode code) {
        super(code);
    }

    /**
     * 创建模块业务异常并保留原因。
     *
     * @param code 模块错误码
     * @param cause 原始异常
     */
    public ExternalSourceException(
        ExternalSourceErrorCode code,
        Throwable cause) {
        super(code, cause);
    }
}

package com.morningtider.spk.signing.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 独立签发和验签的业务异常。
 */
public class SigningException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建签名操作错误。
     *
     * @param code 安全可展示的错误
     */
    public SigningException(SigningErrorCode code) {
        super(code);
    }

    /**
     * 保留底层操作异常用于故障追踪。
     *
     * @param code 业务错误
     * @param cause 底层异常
     */
    public SigningException(SigningErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

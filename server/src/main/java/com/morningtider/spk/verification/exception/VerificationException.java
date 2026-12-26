package com.morningtider.spk.verification.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 自动验收接口异常，向管理员返回稳定的提示。
 */
public class VerificationException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 按验收错误码创建异常。
     *
     * @param code 业务错误码
     */
    public VerificationException(VerificationErrorCode code) {
        super(code);
    }

    /**
     * 保留底层异常以便定位问题。
     *
     * @param code 业务错误码
     * @param cause 原始异常
     */
    public VerificationException(VerificationErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

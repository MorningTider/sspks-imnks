package com.morningtider.spk.acceptance.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/** 验收异常不回显连接参数、授权密码或原始终端输出。 */
public class AcceptanceException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 构造验收异常。
     *
     * @param code 业务错误码
     */
    public AcceptanceException(AcceptanceErrorCode code) {
        super(code);
    }

    /**
     * 保留底层异常链。
     *
     * @param code 业务错误码
     * @param cause 调用异常
     */
    public AcceptanceException(AcceptanceErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

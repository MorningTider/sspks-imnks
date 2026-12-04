package com.morningtider.spk.common.component;

import java.io.Serial;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 可向调用方返回的业务异常。
 */
@Getter
public class ServiceException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String errorCode;

    /**
     * 按错误码创建业务异常。
     *
     * @param code 错误定义
     */
    public ServiceException(ServiceCode code) {
        this(code, null);
    }

    /**
     * 按错误码创建业务异常，并保留原始原因。
     *
     * @param code 错误定义
     * @param cause 原始异常
     */
    public ServiceException(ServiceCode code, Throwable cause) {
        super(code.getMessage(), cause);
        this.status = code.getStatus();
        this.errorCode = code.getCode();
    }
}

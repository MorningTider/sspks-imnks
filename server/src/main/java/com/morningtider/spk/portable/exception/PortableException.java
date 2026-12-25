package com.morningtider.spk.portable.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 导入导出异常，业务消息不包含文件原文。
 */
public class PortableException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建可展示的错误。
     *
     * @param code 业务错误码
     */
    public PortableException(PortableErrorCode code) {
        super(code);
    }

    /**
     * 保留格式解析的底层错误。
     *
     * @param code 业务错误码
     * @param cause 底层异常
     */
    public PortableException(PortableErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

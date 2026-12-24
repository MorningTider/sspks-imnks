package com.morningtider.spk.diff.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 对比业务异常，避免将文件路径和原始归档错误返回给客户端。
 */
public class DiffException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建对比业务错误。
     *
     * @param code 失败原因
     */
    public DiffException(DiffErrorCode code) {
        super(code);
    }

    /**
     * 创建对比业务错误并保留底层异常。
     *
     * @param code 失败原因
     * @param cause 归档或文件读取错误
     */
    public DiffException(DiffErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

package com.morningtider.spk.build.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 构建任务模块可由统一异常处理器返回的业务异常。
 */
public class BuildException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建模块业务异常。
     *
     * @param code 模块错误码
     */
    public BuildException(BuildErrorCode code) {
        super(code);
    }

    /**
     * 创建模块业务异常并保留原因。
     *
     * @param code 模块错误码
     * @param cause 原始异常
     */
    public BuildException(BuildErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

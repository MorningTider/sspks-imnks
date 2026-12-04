package com.morningtider.spk.artifact.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 安装包模块可由统一异常处理器返回的业务异常。
 */
public class ArtifactException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建模块业务异常。
     *
     * @param code 模块错误码
     */
    public ArtifactException(ArtifactErrorCode code) {
        super(code);
    }

    /**
     * 创建模块业务异常并保留原因。
     *
     * @param code 模块错误码
     * @param cause 原始异常
     */
    public ArtifactException(ArtifactErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

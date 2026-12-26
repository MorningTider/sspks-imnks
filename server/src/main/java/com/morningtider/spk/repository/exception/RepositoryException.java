package com.morningtider.spk.repository.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 套件仓库管理业务异常。
 */
public class RepositoryException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 按仓库错误码生成业务异常。
     *
     * @param code 仓库错误码
     */
    public RepositoryException(RepositoryErrorCode code) {
        super(code);
    }
}

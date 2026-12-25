package com.morningtider.spk.projectaccess.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 授权和成员草稿操作异常。
 */
public class ProjectAccessException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建不含原始输入的业务异常。
     *
     * @param code 权限模块错误
     */
    public ProjectAccessException(ProjectAccessErrorCode code) {
        super(code);
    }
}

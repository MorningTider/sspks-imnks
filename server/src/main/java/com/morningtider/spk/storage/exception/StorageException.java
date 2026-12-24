package com.morningtider.spk.storage.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/** 容量管理异常，不输出服务端路径。 */
public class StorageException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 返回固定的容量管理错误。
     *
     * @param code 模块错误码
     */
    public StorageException(StorageErrorCode code) {
        super(code);
    }
}

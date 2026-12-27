package com.morningtider.spk.platform.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 资源拉取配置异常。
 */
public class ResourceFetchException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 报告范围或策略冲突。
     *
     * @param code 业务错误
     */
    public ResourceFetchException(ResourceFetchErrorCode code) {
        super(code);
    }

    /**
     * 保留持久化数据解析异常。
     *
     * @param code 业务错误
     * @param cause 根因
     */
    public ResourceFetchException(ResourceFetchErrorCode code,
        Throwable cause) {
        super(code, cause);
    }
}

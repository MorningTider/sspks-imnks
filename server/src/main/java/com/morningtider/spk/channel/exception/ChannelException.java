package com.morningtider.spk.channel.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 私有渠道的受控错误，不包含访问凭据。
 */
public class ChannelException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 以公开错误码创建异常。
     *
     * @param code 模块错误
     */
    public ChannelException(ChannelErrorCode code) {
        super(code);
    }

    /**
     * 保留内部异常用于诊断。
     *
     * @param code 模块错误
     * @param cause 原异常
     */
    public ChannelException(ChannelErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

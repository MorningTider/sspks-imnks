package com.morningtider.spk.platform.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * Webhook 通道可返回的业务异常。
 */
public class PlatformWebhookException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 用业务错误码创建异常。
     *
     * @param code Webhook 错误码
     */
    public PlatformWebhookException(PlatformWebhookErrorCode code) {
        super(code);
    }
}

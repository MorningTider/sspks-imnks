package com.morningtider.spk.device.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/**
 * 仅将受控的设备错误提示返回给客户端。
 */
public class DeviceException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 构造设备异常。
     *
     * @param code 错误定义
     */
    public DeviceException(DeviceErrorCode code) {
        super(code);
    }

    /**
     * 保留内部异常原因。
     *
     * @param code 错误定义
     * @param cause 内部异常
     */
    public DeviceException(DeviceErrorCode code, Throwable cause) {
        super(code, cause);
    }
}

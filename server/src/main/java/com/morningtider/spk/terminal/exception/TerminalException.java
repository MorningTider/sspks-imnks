package com.morningtider.spk.terminal.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/** 终端授权与连接异常。 */
public class TerminalException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建已脱敏的终端错误。
     *
     * @param code 终端错误码
     */
    public TerminalException(TerminalErrorCode code) {
        super(code);
    }
}

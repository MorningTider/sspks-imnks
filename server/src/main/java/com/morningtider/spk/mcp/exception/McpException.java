package com.morningtider.spk.mcp.exception;

import com.morningtider.spk.common.component.ServiceException;
import java.io.Serial;

/** 外部 MCP 接入的管理异常。 */
public class McpException extends ServiceException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 创建可通过管理 API 返回的业务错误。 */
    public McpException(McpErrorCode code) {
        super(code);
    }
}

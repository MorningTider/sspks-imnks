package com.morningtider.spk.mcp.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 外部 MCP 接入的管理错误。 */
@Getter
@AllArgsConstructor
public enum McpErrorCode implements ServiceCode {
    INVALID_TOKEN_CONFIGURATION("0080001",
        HttpStatus.BAD_REQUEST,
        "请检查令牌名称、项目和有效期");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

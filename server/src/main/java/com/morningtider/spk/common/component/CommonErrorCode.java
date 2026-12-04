package com.morningtider.spk.common.component;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 统一 HTTP 异常处理使用的通用错误码。
 */
@Getter
@AllArgsConstructor
public enum CommonErrorCode implements ServiceCode {
    ACCESS_DENIED("403", HttpStatus.FORBIDDEN, "没有访问权限"),
    INTERNAL_ERROR("500", HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

package com.morningtider.spk.source.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 第三方套件源模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum ExternalSourceErrorCode implements ServiceCode {
    EXTERNAL_CATALOG_INVALID(
        "0060001",
        HttpStatus.BAD_REQUEST,
        "第三方套件目录格式无效或超出预览限制");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

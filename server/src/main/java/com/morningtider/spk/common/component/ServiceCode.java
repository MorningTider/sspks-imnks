package com.morningtider.spk.common.component;

import org.springframework.http.HttpStatus;

/**
 * 平台异常码契约。
 */
public interface ServiceCode {
    /**
     * 获取稳定的错误码。
     */
    String getCode();

    /**
     * 获取对应的 HTTP 状态。
     */
    HttpStatus getStatus();

    /**
     * 获取面向调用方的提示。
     */
    String getMessage();
}

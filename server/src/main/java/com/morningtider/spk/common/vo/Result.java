package com.morningtider.spk.common.vo;

import java.io.Serial;
import java.io.Serializable;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 平台 JSON 接口的统一响应。
 */
@Getter
@AllArgsConstructor
public class Result<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 接口返回码。
     */
    private final String code;

    /**
     * 返回信息。
     */
    private final String msg;

    /**
     * 可供调用方识别的错误码。
     */
    private final String errorCode;

    /**
     * 响应数据。
     */
    private final T data;
}

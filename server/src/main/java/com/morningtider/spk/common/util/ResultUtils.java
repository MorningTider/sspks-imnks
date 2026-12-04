package com.morningtider.spk.common.util;

import com.morningtider.spk.common.vo.Result;

/**
 * 创建统一接口响应。
 */
public final class ResultUtils {

    private ResultUtils() {}

    /**
     * 返回带数据的成功响应。
     *
     * @param data 响应数据
     * @param <T> 响应数据的类型
     * @return 包含业务数据的成功响应
     */
    public static <T> Result<T> success(T data) {
        return new Result<>("0", "操作成功", null, data);
    }

    /**
     * 返回无数据的成功响应。
     *
     * @return 不含业务数据的成功响应
     */
    public static Result<Void> success() {
        return success(null);
    }

    /**
     * 返回带错误码的失败响应。
     *
     * @param errorCode 稳定的错误码
     * @param msg 面向调用方的提示
     * @return 带错误码的失败响应
     */
    public static Result<Void> failure(String errorCode, String msg) {
        return new Result<>("1", msg, errorCode, null);
    }
}

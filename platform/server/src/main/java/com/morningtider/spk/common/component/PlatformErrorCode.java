package com.morningtider.spk.common.component;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 平台已定义的错误码、HTTP 状态与公开提示。
 */
@Getter
@AllArgsConstructor
public enum PlatformErrorCode implements ServiceCode {
    SPK_READ_FAILED(
        "0010001",
        HttpStatus.BAD_REQUEST,
        "安装包读取或格式检查失败"
    ),
    SPK_VERSION_CONFLICT(
        "0010002",
        HttpStatus.CONFLICT,
        "同版本同架构存在不同内容，请增加构建修订号"
    ),
    SPK_NOT_FOUND("0010003", HttpStatus.NOT_FOUND, "安装包不存在"),
    SPK_STATE_CONFLICT(
        "0010004",
        HttpStatus.CONFLICT,
        "安装包状态已变更，请刷新后重试"
    ),
    INVALID_ADMIN_PASSWORD(
        "0020001",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "ADMIN_PASSWORD 至少需要 12 个字符"
    ),
    ACCESS_DENIED("403", HttpStatus.FORBIDDEN, "没有访问权限"),
    INTERNAL_ERROR("500", HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

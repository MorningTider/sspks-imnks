package com.morningtider.spk.auth.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 账号与认证模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum AuthErrorCode implements ServiceCode {
    INVALID_ADMIN_PASSWORD("0020001",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "ADMIN_PASSWORD 至少需要 12 个字符"),
    INVALID_WORKER_PASSWORD("0020002",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "SPK_WORKER_PASSWORD 必须为 64 位小写十六进制字符串"),
    ADMIN_NEW_PASSWORD_INVALID("0020003",
        HttpStatus.BAD_REQUEST,
        "新密码应与当前密码不同，至少 12 个字符且不超过 72 字节"),
    ADMIN_CURRENT_PASSWORD_INVALID("0020004",
        HttpStatus.BAD_REQUEST,
        "当前密码不正确"),
    ADMIN_PASSWORD_CHANGED("0020005",
        HttpStatus.CONFLICT,
        "密码已变更，请重新登录"),
    ADMIN_SETUP_DENIED("0020006",
        HttpStatus.FORBIDDEN,
        "首次注册未开放或初始化令牌不正确"),
    ADMIN_SETUP_INPUT("0020007",
        HttpStatus.BAD_REQUEST,
        "账号需为 3 至 64 位字母、数字或 ._-，密码至少 12 个字符且不超过 72 字节"),
    ACCOUNT_ALREADY_EXISTS("0020008", HttpStatus.CONFLICT, "账号已存在"),
    ACCOUNT_LOGIN_FAILED("0020009",
        HttpStatus.UNAUTHORIZED,
        "账号或密码不正确"),
    INVALID_WORKER_REGISTRATIONS("0020010",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "SPK_WORKER_REGISTRATIONS 需要不同的节点名称及独立的 64 位小写十六进制凭证");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

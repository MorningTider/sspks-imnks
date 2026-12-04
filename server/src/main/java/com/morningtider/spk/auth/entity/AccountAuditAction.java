package com.morningtider.spk.auth.entity;

/**
 * 账号审计中记录的认证和会话操作。
 */
public enum AccountAuditAction {
    LOGIN_SUCCEEDED,
    LOGIN_FAILED,
    LOGOUT,
    PASSWORD_CHANGED,
}

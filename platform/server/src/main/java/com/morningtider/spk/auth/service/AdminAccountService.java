package com.morningtider.spk.auth.service;

import org.springframework.security.core.userdetails.UserDetailsService;

/**
 * 平台管理员账号的认证与凭证维护。
 */
public interface AdminAccountService extends UserDetailsService {
    /**
     * 核对当前密码后更新账号的密码哈希。
     *
     * @param username 登录名
     * @param currentPassword 当前密码
     * @param newPassword 新密码
     */
    void changePassword(
        String username,
        String currentPassword,
        String newPassword
    );
}

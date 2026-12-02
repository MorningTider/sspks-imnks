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

    /**
     * 获取首次注册是否开放。
     *
     * @return 当前无管理员且已配置注册令牌
     */
    boolean registrationAvailable();

    /**
     * 使用部署时设置的令牌注册第一个管理员。
     *
     * @param username 用户自选账号
     * @param password 用户自选密码
     * @param token 首次注册令牌
     */
    void register(String username, String password, String token);
}

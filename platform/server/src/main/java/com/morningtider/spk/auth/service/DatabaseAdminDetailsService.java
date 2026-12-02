package com.morningtider.spk.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import com.morningtider.spk.auth.mapper.AdminAccountMapper;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.dao.DataAccessException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 从数据库加载管理员账号，并在首次部署时初始化。
 */
@Service
@DependsOnDatabaseInitialization
public class DatabaseAdminDetailsService implements AdminAccountService {

    private final PasswordEncoder passwordEncoder =
        PasswordEncoderFactories.createDelegatingPasswordEncoder();

    @Resource
    private AdminAccountMapper adminAccountMapper;

    @Value("${platform.admin-user}")
    private String bootstrapUsername;

    @Value("${platform.admin-password}")
    private String bootstrapPassword;

    /**
     * 仅在管理员表为空时创建初始账号。
     */
    @PostConstruct
    public void initialize() {
        try {
            if (adminAccountMapper.selectCount(null) != 0) {
                return;
            }
            if (bootstrapPassword.length() < 12) {
                throw new ServiceException(
                    PlatformErrorCode.INVALID_ADMIN_PASSWORD
                );
            }
            AdminAccountDo account = new AdminAccountDo();
            account.setUsername(bootstrapUsername);
            account.setPasswordHash(passwordEncoder.encode(bootstrapPassword));
            try {
                adminAccountMapper.insert(account);
            } catch (DataAccessException exception) {
                if (adminAccountMapper.selectById(bootstrapUsername) == null) {
                    throw exception;
                }
            }
        } finally {
            bootstrapPassword = null;
        }
    }

    /**
     * 按登录名加载数据库中的管理员。
     *
     * @param username 登录名
     * @return Spring Security 使用的账号信息
     * @throws UsernameNotFoundException 账号不存在时抛出
     */
    @Override
    public UserDetails loadUserByUsername(String username) {
        AdminAccountDo account = adminAccountMapper.selectById(username);
        if (account == null) {
            throw new UsernameNotFoundException(
                "Administrator account not found"
            );
        }
        return User.withUsername(account.getUsername())
            .password(account.getPasswordHash())
            .roles("ADMIN")
            .build();
    }

    // prettier-ignore
    @Override
    public void changePassword(String username
            , String currentPassword
            , String newPassword) {
        if (newPassword == null || newPassword.length() < 12
                || newPassword.isBlank() || newPassword.getBytes(StandardCharsets.UTF_8).length > 72
                || newPassword.equals(currentPassword)) {
            throw new ServiceException(PlatformErrorCode.ADMIN_NEW_PASSWORD_INVALID);
        }
        AdminAccountDo account = adminAccountMapper.selectById(username);
        if (currentPassword == null || currentPassword.getBytes(StandardCharsets.UTF_8).length > 72
                || account == null || !passwordEncoder.matches(currentPassword, account.getPasswordHash())) {
            throw new ServiceException(PlatformErrorCode.ADMIN_CURRENT_PASSWORD_INVALID);
        }
        int changed = adminAccountMapper.update(Wrappers.lambdaUpdate(AdminAccountDo.class)
            .eq(AdminAccountDo::getUsername, username)
            .eq(AdminAccountDo::getPasswordHash, account.getPasswordHash())
            .set(AdminAccountDo::getPasswordHash, passwordEncoder.encode(newPassword)));
        if (changed != 1) {
            throw new ServiceException(PlatformErrorCode.ADMIN_PASSWORD_CHANGED);
        }
    }
}

package com.morningtider.spk.device.component;

import com.morningtider.spk.device.entity.DeviceDo;
import com.morningtider.spk.projectaccess.mapper.MemberAccessMapper;
import com.morningtider.spk.terminal.dto.TerminalDto.Authorization;
import jakarta.annotation.Resource;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

/**
 * 建立终端或配置 Agent 前，重新验证当前工作台账号和操作人确认的 SSH 目标。
 */
@Component
public class DeviceSshAuthorization {

    @Resource
    private AuthenticationManager accountAuthenticationManager;

    @Resource
    private MemberAccessMapper members;

    /**
     * 校验最新账号权限、设备身份及生产环境授权。
     *
     * @param actor 工作台账号
     * @param target 已保存的设备
     * @param authorization 本次操作确认
     * @param allowTerminalMember 仅交互终端允许获得设备授权的普通成员
     * @return 本次操作是否允许
     */
    public boolean authorized(String actor,
        DeviceDo target,
        Authorization authorization,
        boolean allowTerminalMember) {
        if (target == null ||
            authorization == null ||
            authorization.password() == null ||
            authorization.password().isEmpty() ||
            !target.isEnabled() ||
            target.getCiphertext() == null ||
            target.getFingerprint() == null ||
            !target.getFingerprint().equals(authorization.fingerprint()) ||
            !target.getHost().equals(authorization.host()) ||
            target.getPort() != authorization.port() ||
            !target.getUsername().equals(authorization.username()) ||
            !target.getEnvironment().equals(authorization.environment()) ||
            (!"TEST".equals(target.getEnvironment()) &&
                !authorization.productionConfirmed())) return false;
        try {
            Authentication confirmed =
                accountAuthenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(actor,
                        authorization.password()));
            return (confirmed.isAuthenticated() &&
                actor.equals(confirmed.getName()) &&
                confirmed
                    .getAuthorities()
                    .stream()
                    .anyMatch(role ->
                            "ROLE_ADMIN".equals(role.getAuthority()) ||
                            (allowTerminalMember &&
                                "ROLE_USER".equals(role.getAuthority()) &&
                                members.terminal(actor, target.getId()))));
        } catch (AuthenticationException failure) {
            return false;
        }
    }
}

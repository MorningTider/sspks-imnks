package com.morningtider.spk.auth.controller;

import com.morningtider.spk.auth.entity.AccountAuditAction;
import com.morningtider.spk.auth.exception.AuthErrorCode;
import com.morningtider.spk.auth.exception.AuthException;
import com.morningtider.spk.auth.service.AccountAuditService;
import com.morningtider.spk.auth.service.AdminAccountService;
import com.morningtider.spk.auth.vo.AccountAuditVo;
import com.morningtider.spk.auth.vo.AccountRegistrationRequest;
import com.morningtider.spk.auth.vo.AccountSessionVo;
import com.morningtider.spk.auth.vo.AdminPasswordRequest;
import com.morningtider.spk.auth.vo.AdminSetupVo;
import com.morningtider.spk.auth.vo.CsrfTokenVo;
import com.morningtider.spk.auth.vo.CurrentUserVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import java.util.List;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员会话接口。
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    @Resource
    private AdminAccountService adminAccountService;

    @Resource
    private AccountAuditService accountAuditService;

    @Resource
    private AuthenticationManager accountAuthenticationManager;

    @Resource
    private SessionAuthenticationStrategy accountSessionAuthenticationStrategy;

    @Resource
    private SecurityContextRepository accountSecurityContextRepository;

    @Resource
    private CookieCsrfTokenRepository accountCsrfTokenRepository;

    /**
     * 校验用户账号与密码并建立登录会话。
     *
     * @param username 登录账号
     * @param password 登录密码
     * @param request 当前请求
     * @param response 当前响应
     * @return 登录结果
     * @throws AuthException 账号或密码验证失败时抛出
     */
    // prettier-ignore
    @PostMapping("/login")
    public Result<Void> login(@RequestParam String username
            , @RequestParam String password
            , HttpServletRequest request
            , HttpServletResponse response) {
        String loginName = username.trim();
        Authentication identity;
        try {
            identity = accountAuthenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(loginName, password));
        } catch (BadCredentialsException exception) {
            String auditableName = loginName.matches("[a-zA-Z0-9_.-]{3,64}") ? loginName : null;
            accountAuditService.record(auditableName, AccountAuditAction.LOGIN_FAILED);
            throw new AuthException(AuthErrorCode.ACCOUNT_LOGIN_FAILED, exception);
        }
        accountAuditService.record(identity.getName(), AccountAuditAction.LOGIN_SUCCEEDED);
        accountSessionAuthenticationStrategy.onAuthentication(identity, request, response);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(identity);
        SecurityContextHolder.setContext(context);
        accountSecurityContextRepository.saveContext(context, request, response);
        return ResultUtils.success(null);
    }

    /**
     * 结束登录会话并清除 CSRF 令牌。
     *
     * @param authentication 当前登录身份，未登录时为空
     * @param request 当前请求
     * @param response 当前响应
     * @return 登出结果
     */
    // prettier-ignore
    @PostMapping("/logout")
    public Result<Void> logout(Authentication authentication
            , HttpServletRequest request
            , HttpServletResponse response) {
        clearSession(authentication, request, response);
        if (authentication != null) {
            accountAuditService.record(authentication.getName(), AccountAuditAction.LOGOUT);
        }
        return ResultUtils.success(null);
    }

    // prettier-ignore
    private void clearSession(Authentication authentication
            , HttpServletRequest request
            , HttpServletResponse response) {
        SecurityContextLogoutHandler handler = new SecurityContextLogoutHandler();
        handler.setSecurityContextRepository(accountSecurityContextRepository);
        handler.logout(request, response, authentication);
        new CsrfLogoutHandler(accountCsrfTokenRepository).logout(request, response, authentication);
    }

    /**
     * 获取写请求所需的 CSRF 令牌。
     *
     * @param token Spring Security 提供的 CSRF 令牌
     * @return 令牌值及提交时使用的请求头名称
     */
    @GetMapping("/public/csrf")
    public Result<CsrfTokenVo> csrf(CsrfToken token) {
        return ResultUtils.success(new CsrfTokenVo(token.getToken(), token.getHeaderName()));
    }

    /**
     * 查询管理员可见的最近账号审计记录。
     *
     * @return 最多 100 条最近的账号操作
     */
    @GetMapping("/admin/account/audit")
    public Result<List<AccountAuditVo>> accountAudit() {
        List<AccountAuditVo> events = accountAuditService
            .listRecent()
            .stream()
            .map(event ->
                new AccountAuditVo(event.id(),
                    event.username(),
                    event.action(),
                    event.occurredAt()))
            .toList();
        return ResultUtils.success(events);
    }

    /**
     * 查询当前登录管理员。
     *
     * @param principal 当前登录身份
     * @return 当前管理员的用户信息
     */
    @GetMapping("/admin/me")
    public Result<CurrentUserVo> me(Principal principal) {
        return ResultUtils.success(new CurrentUserVo(principal.getName()));
    }

    /**
     * 查询当前用户是否具备管理员权限。
     *
     * @param identity 当前用户
     * @return 当前用户和管理员标记
     */
    @GetMapping("/account/me")
    public Result<AccountSessionVo> account(Authentication identity) {
        boolean administrator = identity
            .getAuthorities()
            .stream()
            .anyMatch(authority ->
                "ROLE_ADMIN".equals(authority.getAuthority()));
        return ResultUtils.success(new AccountSessionVo(identity.getName(), administrator));
    }

    /**
     * 更新当前管理员密码并退出当前会话。
     *
     * @param passwords 当前密码与新密码
     * @param authentication 当前登录身份
     * @param request 当前请求
     * @param response 当前响应
     * @return 密码更新结果
     */
    // prettier-ignore
    @PostMapping("/admin/password")
    public Result<Void> changePassword(@RequestBody AdminPasswordRequest passwords
            , Authentication authentication
            , HttpServletRequest request
            , HttpServletResponse response) {
        adminAccountService.changePassword(authentication.getName(), passwords.currentPassword(),
            passwords.newPassword());
        clearSession(authentication, request, response);
        accountAuditService.record(authentication.getName(), AccountAuditAction.PASSWORD_CHANGED);
        return ResultUtils.success(null);
    }

    /**
     * 查询首次注册是否开放。
     *
     * @return 注册状态
     */
    @GetMapping("/public/admin-setup")
    public Result<AdminSetupVo> setup() {
        return ResultUtils.success(new AdminSetupVo(adminAccountService.registrationAvailable()));
    }

    /**
     * 注册用户，空库中的首个账号获得管理员角色。
     *
     * @param request 用户自选账号、密码和初始化令牌
     * @return 注册结果
     */
    @PostMapping("/public/register")
    public Result<Void> register(@RequestBody AccountRegistrationRequest request) {
        adminAccountService.register(request.username(),
            request.password(),
            request.token());
        return ResultUtils.success(null);
    }
}

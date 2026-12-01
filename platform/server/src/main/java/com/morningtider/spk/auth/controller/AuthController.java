package com.morningtider.spk.auth.controller;

import com.morningtider.spk.auth.vo.CsrfTokenVo;
import com.morningtider.spk.auth.vo.CurrentUserVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import java.security.Principal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员会话接口。
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    /**
     * 获取写请求所需的 CSRF 令牌。
     *
     * @param token Spring Security 提供的 CSRF 令牌
     * @return 令牌值及提交时使用的请求头名称
     */
    @GetMapping("/public/csrf")
    public Result<CsrfTokenVo> csrf(CsrfToken token) {
        return ResultUtils.success(
            new CsrfTokenVo(token.getToken(), token.getHeaderName())
        );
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
}

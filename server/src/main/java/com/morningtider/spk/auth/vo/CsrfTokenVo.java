package com.morningtider.spk.auth.vo;

/**
 * 提交写请求时需要的 CSRF 令牌及请求头名称。
 */
public record CsrfTokenVo(String token, String headerName) {}

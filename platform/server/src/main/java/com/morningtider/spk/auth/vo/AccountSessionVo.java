package com.morningtider.spk.auth.vo;

/**
 * 已登录用户的身份与后台访问权限。
 */
public record AccountSessionVo(String username, boolean administrator) {}

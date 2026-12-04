package com.morningtider.spk.platform.vo;

/**
 * 服务状态、目标机型及 DSM 验证状态。
 */
public record PlatformHealthVo(String status, String target, String dsm) {}

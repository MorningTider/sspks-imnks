package com.morningtider.spk.projectaccess.dto;

/**
 * 仅断开当前账号在目标设备上的会话。
 */
public record MemberTerminalRevoked(String deviceId, String username) {}

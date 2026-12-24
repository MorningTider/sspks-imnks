package com.morningtider.spk.device.dto;

/**
 * 已采用的 Agent 清单随解绑被移除。仍在使用的 SSH 连接不受影响。
 *
 * @param id 设备标识
 */
public record DeviceAgentRevoked(String id) {}

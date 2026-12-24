package com.morningtider.spk.device.dto;

import java.util.List;

/**
 * 不包含配对码、密钥或摘要的 Agent 状态。
 */
public record DeviceAgentStatusDto(boolean paired,
    boolean online,
    List<String> capabilities,
    Long lastSeenAt,
    Long snapshotAt,
    Long expiresAt,
    Long pairedAt,
    Long rotatedAt) {}

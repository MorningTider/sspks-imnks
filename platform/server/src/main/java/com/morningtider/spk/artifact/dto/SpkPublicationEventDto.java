package com.morningtider.spk.artifact.dto;

/**
 * 业务层使用的套件发布状态变更记录。
 */
public record SpkPublicationEventDto(
    String previousState,
    String newState,
    String actor,
    String occurredAt
) {}

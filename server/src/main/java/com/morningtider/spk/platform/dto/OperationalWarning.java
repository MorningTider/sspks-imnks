package com.morningtider.spk.platform.dto;

/**
 * 当前未解除的问题，按类型和项目合并，无需单独维护告警表。
 */
public record OperationalWarning(String kind, String project, int count) {}

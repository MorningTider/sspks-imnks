package com.morningtider.spk.channel.entity;

/**
 * 按设备读取灰度观察状态。批次成员只计仍在供源且启用保护的订阅。
 */
public record GuardFeedbackDo(String deviceId,
    String feedback,
    int members,
    int failed,
    int unknown) {}

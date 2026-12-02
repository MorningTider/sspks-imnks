package com.morningtider.spk.source.vo;

/**
 * 第三方源的发现间隔配置。
 */
public record ExternalSourceSyncRequest(int intervalMinutes) {}

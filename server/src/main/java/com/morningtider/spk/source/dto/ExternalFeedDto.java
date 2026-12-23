package com.morningtider.spk.source.dto;

import java.util.List;

/**
 * 管理员对单个第三方源的实时供源选择。
 */
public record ExternalFeedDto(boolean enabled,
    int priority,
    List<String> allowIds,
    List<String> denyIds,
    boolean fallback,
    String revision,
    FeedAdapterDto adapter) {}

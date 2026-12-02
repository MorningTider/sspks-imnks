package com.morningtider.spk.source.dto;

/**
 * 可复用的第三方套件源配置。
 */
public record ExternalSourceConfigDto(String id,
    String name,
    String url,
    String firmware) {}

package com.morningtider.spk.source.vo;

/**
 * 可复用的第三方套件源配置。
 */
public record ExternalSourceConfigVo(String id,
    String name,
    String url,
    String firmware,
    String model) {}

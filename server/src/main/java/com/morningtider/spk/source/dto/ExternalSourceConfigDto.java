package com.morningtider.spk.source.dto;

/**
 * 可复用的第三方套件源配置。
 */
public record ExternalSourceConfigDto(String id,
    String name,
    String url,
    String firmware,
    String model) {
    /** 兼容旧策略读取与保存，已有目标不会因旧客户端缺省字段被抹除。 */
    public ExternalSourceConfigDto(String id,
        String name,
        String url,
        String firmware) {
        this(id, name, url, firmware, null);
    }
}

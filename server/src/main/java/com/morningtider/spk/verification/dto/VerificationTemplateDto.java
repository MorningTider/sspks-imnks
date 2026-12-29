package com.morningtider.spk.verification.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 可复用的验收模板修订及项目快照来源。
 */
public record VerificationTemplateDto(String id,
    long revision,
    String name,
    String actor,
    long createdAt,
    String approvedBy,
    Long approvedAt,
    boolean composite,
    JsonNode policy) {
    /** 项目引用的精确模板修订。 */
    public record Reference(String id, long revision) {}

    /** 历史来源与项目版本，未使用模板时来源字段为空。 */
    public record History(long revision,
        String actor,
        long createdAt,
        String templateId,
        Long templateRevision,
        String templateName) {}
}

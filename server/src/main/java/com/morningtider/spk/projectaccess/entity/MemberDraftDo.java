package com.morningtider.spk.projectaccess.entity;

/**
 * 草稿正文和提交身份，仅对已授权的读者加载。
 */
public record MemberDraftDo(String id,
    String projectId,
    String revision,
    String digest,
    String format,
    String content,
    String creator,
    long createdAt) {}

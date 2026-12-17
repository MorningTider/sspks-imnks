package com.morningtider.spk.platform.dto;

/**
 * 管理员可见的策略保存记录，旧版未记录的操作人留空。
 */
public record PolicyRevision(long revision, String operator, String savedAt) {}

package com.morningtider.spk.auth.vo;

/**
 * 账号操作及其发生时间。
 *
 * @param id 审计记录标识
 * @param username 账号，无法识别时为空
 * @param action 操作类型
 * @param occurredAt 发生时间的 Unix 毫秒值
 */
public record AccountAuditVo(String id,
    String username,
    String action,
    long occurredAt) {}

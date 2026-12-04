package com.morningtider.spk.auth.service;

import com.morningtider.spk.auth.dto.AccountAuditDto;
import com.morningtider.spk.auth.entity.AccountAuditAction;
import java.util.List;

/**
 * 保存账号认证和会话操作的审计记录。
 */
public interface AccountAuditService {
    /**
     * 记录账号操作与发生时间。
     *
     * @param username 已认证账号或符合账号格式的登录名
     * @param action 账号操作
     */
    void record(String username, AccountAuditAction action);

    /**
     * 查询最近的账号操作。
     *
     * @return 按发生时间倒序排列的记录
     */
    List<AccountAuditDto> listRecent();
}

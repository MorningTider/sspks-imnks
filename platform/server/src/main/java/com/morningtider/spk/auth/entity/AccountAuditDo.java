package com.morningtider.spk.auth.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 持久化记录账号认证和会话操作。
 */
@Data
@TableName("spk_account_audit")
public class AccountAuditDo {

    @TableId
    private String id;

    private String username;
    private String action;
    private long occurredAt;
}

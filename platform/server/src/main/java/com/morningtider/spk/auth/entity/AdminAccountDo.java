package com.morningtider.spk.auth.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 管理员账号和用于校验登录的密码哈希。
 */
@Data
@TableName("spk_admin_accounts")
public class AdminAccountDo {

    @TableId
    private String username;

    private String passwordHash;
}

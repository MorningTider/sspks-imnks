package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.ToString;

/**
 * 保存 Git 仓库的访问凭证及适用来源。
 */
@Data
@TableName("upstream_git_credentials")
public class GitCredentialDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String name;
    private String origin;
    private String username;
    private Boolean enabled;

    @ToString.Exclude
    private String encryptedSecret;
}

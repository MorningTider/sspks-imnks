package com.morningtider.spk.upstream.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 记录上游项目绑定的 Git 凭证。
 */
@Data
@TableName("upstream_project_credentials")
public class UpstreamProjectCredentialDo {

    @TableId(type = IdType.INPUT)
    private String projectId;

    private String credentialId;
}

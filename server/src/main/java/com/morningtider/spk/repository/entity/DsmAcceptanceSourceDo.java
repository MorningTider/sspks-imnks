package com.morningtider.spk.repository.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 为单个套件保留限时验收地址和该地址当前提供的产物。
 */
@Data
@TableName("spk_dsm_acceptance_sources")
public class DsmAcceptanceSourceDo {

    @TableId(type = IdType.INPUT)
    private String packageId;

    private String tokenHash;
    private String artifactId;
    private long expiresAt;
}

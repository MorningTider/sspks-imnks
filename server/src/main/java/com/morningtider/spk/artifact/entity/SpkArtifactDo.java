package com.morningtider.spk.artifact.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * SPK 安装包持久化记录。
 * 同一包、版本和架构只允许保存一份不可变内容。
 */
@Data
@TableName("spk_artifacts")
public class SpkArtifactDo {

    /**
     * 产物唯一标识。
     */
    @TableId(type = IdType.INPUT)
    private String id;

    /**
     * SPK 包标识。
     */
    private String packageId;

    /**
     * SPK 完整版本号。
     */
    private String version;

    /**
     * 声明的处理器架构。
     */
    private String arch;

    /**
     * 套件显示名称。
     */
    private String displayName;

    /**
     * 安装包 SHA-256 摘要。
     */
    private String sha256;

    /**
     * 安装包大小，单位字节。
     */
    private Long sizeBytes;

    /**
     * 发布状态：DRAFT、PUBLISHED、WITHDRAWN。
     */
    private String state;

    /**
     * UTC 创建时间。
     */
    private String createdAt;

    private String maintainer;
    private String description;
    private String minimumDsm;
    private String maximumDsm;
    private String models;
    private String excludedModels;
    private String excludedArchitectures;
    private Boolean metadataRecorded;
}

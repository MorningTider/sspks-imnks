package com.morningtider.spk.ai.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.ToString;

/**
 * 持久化的模型服务和凭证密文。
 */
@Data
@TableName("spk_ai_providers")
public class AiProviderDo {

    @TableId
    private String name;

    private String baseUrl;
    private String model;
    private Integer timeoutSeconds;
    private Boolean enabled;

    @ToString.Exclude
    private String encryptedKey;

    @TableField(exist = false)
    private String protocol;

    @TableField(exist = false)
    private String modelIds;
}

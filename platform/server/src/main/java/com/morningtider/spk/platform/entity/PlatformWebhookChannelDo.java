package com.morningtider.spk.platform.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 管理台设置的 Webhook 通道，令牌仅保存密文。
 */
@Data
@TableName("spk_webhook_channels")
public class PlatformWebhookChannelDo {

    @TableId(type = IdType.INPUT)
    private String id;

    private String name;
    private String url;
    private String categories;
    private boolean enabled;
    private String encryptedToken;
}

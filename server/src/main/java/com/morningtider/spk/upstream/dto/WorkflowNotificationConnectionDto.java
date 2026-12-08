package com.morningtider.spk.upstream.dto;

/** 通知连接的公开配置与提交时可选的新密钥。 */
public record WorkflowNotificationConnectionDto(String id,
    String name,
    Channel channel,
    String address,
    String corporation,
    Integer agentId,
    boolean credentialConfigured,
    String secret,
    String recipient,
    String signingSecret) {
    public enum Channel {
        WEBHOOK,
        BOT,
        WECOM_APP,
        WECHAT,
        EMAIL,
        FEISHU,
        SYNOLOGY_CHAT,
        TELEGRAM,
        IYUU,
    }
}

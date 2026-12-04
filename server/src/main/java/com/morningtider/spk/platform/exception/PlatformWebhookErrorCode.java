package com.morningtider.spk.platform.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 平台 Webhook 配置错误。
 */
@Getter
@AllArgsConstructor
public enum PlatformWebhookErrorCode implements ServiceCode {
    CHANNEL_INVALID("0090001",
        HttpStatus.BAD_REQUEST,
        "请检查通道名称、HTTPS 地址和订阅类别"),
    CHANNEL_MISSING("0090002", HttpStatus.NOT_FOUND, "Webhook 通道不存在"),
    CHANNEL_HOST_DENIED("0090003",
        HttpStatus.BAD_REQUEST,
        "Webhook 主机不在部署允许列表内"),
    CHANNEL_KEY_INVALID("0090004",
        HttpStatus.SERVICE_UNAVAILABLE,
        "Webhook 令牌密钥不可用"),
    CHANNEL_LIMIT("0090005", HttpStatus.CONFLICT, "Webhook 通道已达上限");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

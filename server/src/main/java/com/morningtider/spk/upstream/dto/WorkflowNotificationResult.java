package com.morningtider.spk.upstream.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** 投递结果，仅包含平台定义的诊断，不暴露上游原始响应或凭证。 */
public record WorkflowNotificationResult(Code code, String message) {
    /** 渠道受理或失败的原因。 */
    @Getter
    @AllArgsConstructor
    public enum Code {
        ACCEPTED("通知渠道已受理。"),
        HOST_NOT_ALLOWED("主机未列入服务器的出站允许列表。"),
        DNS_FAILED("无法解析通知主机。"),
        CONNECT_FAILED("无法连接到通知主机，请检查地址、端口及网络。"),
        TIMEOUT("通知渠道连接或响应超时。"),
        TLS_FAILED("TLS 校验失败，请检查端口、加密方式和证书。"),
        AUTH_FAILED("渠道认证失败，请检查 SMTP 授权码或渠道凭证。"),
        INVALID_RECIPIENT("收件人为空或格式不正确。"),
        MESSAGE_TOO_LARGE("渲染后的通知内容过长。"),
        RATE_LIMITED("通知渠道限制了发送频率。"),
        PROVIDER_UNAVAILABLE("通知渠道暂时不可用。"),
        REJECTED("通知渠道拒绝了请求，请检查收件信息和渠道配置。"),
        CONFIGURATION_ERROR("通知连接或凭证配置不可用。"),
        DELIVERY_FAILED("发送失败，渠道未返回可识别的原因。");

        private final String message;

        /** 此类结果有机会随网络或渠道恢复而自行消失。 */
        public boolean retryable() {
            return switch (this) {
                case
                    DNS_FAILED,
                    CONNECT_FAILED,
                    TIMEOUT,
                    RATE_LIMITED,
                    PROVIDER_UNAVAILABLE,
                    DELIVERY_FAILED -> true;
                default -> false;
            };
        }
    }

    /** 添加用户可见的说明。 */
    public static WorkflowNotificationResult from(Code code) {
        return new WorkflowNotificationResult(code, code.getMessage());
    }
}

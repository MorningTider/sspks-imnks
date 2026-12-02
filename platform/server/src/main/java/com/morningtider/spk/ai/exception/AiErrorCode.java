package com.morningtider.spk.ai.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * AI 服务模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum AiErrorCode implements ServiceCode {
    AI_PROVIDER_NOT_FOUND("0050001", HttpStatus.NOT_FOUND, "AI 服务未配置"),
    AI_PROVIDER_CONFIG("0050002",
        HttpStatus.BAD_REQUEST,
        "AI 服务地址、模型或超时配置无效"),
    AI_CREDENTIAL_MISSING("0050003", HttpStatus.CONFLICT, "AI 服务密钥未配置"),
    AI_PROVIDER_UNAVAILABLE("0050004",
        HttpStatus.BAD_GATEWAY,
        "AI 服务未返回有效的模型列表"),
    AI_SECRET_UNAVAILABLE("0050005",
        HttpStatus.SERVICE_UNAVAILABLE,
        "AI 密钥加密配置不可用"),
    AI_PROVIDER_DISABLED("0050006", HttpStatus.CONFLICT, "AI 服务已停用"),
    AI_ENDPOINT_CHANGED("0050007",
        HttpStatus.BAD_REQUEST,
        "修改服务地址时，请同时填写新地址的 API Key"),
    AI_CONFIG_CONFLICT("0050008",
        HttpStatus.CONFLICT,
        "AI 服务配置已变化，请刷新后重试"),
    AI_PROVIDER_TIMEOUT("0050009",
        HttpStatus.GATEWAY_TIMEOUT,
        "AI 服务响应超时"),
    AI_JSON_PROBE_FAILED("0050010",
        HttpStatus.BAD_GATEWAY,
        "AI 服务未能完成 JSON 输出检查"),
    AI_TOOL_PROBE_FAILED("0050011",
        HttpStatus.BAD_GATEWAY,
        "AI 服务未能完成工具调用检查");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

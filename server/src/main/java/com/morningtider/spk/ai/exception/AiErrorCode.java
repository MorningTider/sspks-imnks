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
        "修改服务地址或协议时，请同时填写对应的 API Key"),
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
        "AI 服务未能完成工具调用检查"),
    AI_RECIPE_SUGGESTION_INVALID("0050012",
        HttpStatus.BAD_GATEWAY,
        "AI 未返回有效的配方建议"),
    AI_RECIPE_NOTES_INVALID("0050013",
        HttpStatus.BAD_REQUEST,
        "补充说明最多 2000 字符"),
    AI_RECIPE_POLICY_INVALID("0050014",
        HttpStatus.BAD_REQUEST,
        "模型备用顺序或配方预算无效"),
    AI_RECIPE_BUDGET_EXHAUSTED("0050015",
        HttpStatus.TOO_MANY_REQUESTS,
        "此项目的 AI 调用已达到当日预算"),
    AI_RECIPE_REPAIR_INVALID("0050016",
        HttpStatus.BAD_REQUEST,
        "请选择当前提交的失败流水线任务并填写日志片段"),
    AI_RECIPE_REPAIR_LIMIT("0050017",
        HttpStatus.CONFLICT,
        "无法继续生成修复建议，请转人工检查任务状态与修复次数"),
    AI_RECIPE_RATES_INVALID("0050018",
        HttpStatus.SERVICE_UNAVAILABLE,
        "AI 费用单价配置无效"),
    AI_RECIPE_FEE_BUDGET_INVALID("0050019",
        HttpStatus.SERVICE_UNAVAILABLE,
        "AI 每日费用阈值配置无效"),
    AI_RECIPE_FEE_LIMIT_REACHED("0050020",
        HttpStatus.TOO_MANY_REQUESTS,
        "项目当日 AI 估算费用已达到上限"),
    AI_RECIPE_FEE_UNAVAILABLE("0050021",
        HttpStatus.TOO_MANY_REQUESTS,
        "当前模型费率或当日调用用量无法核算，项目已暂停模型调用"),
    AI_DRAFT_INPUT("0050022",
        HttpStatus.BAD_REQUEST,
        "请检查 AI 生成请求和模型选择"),
    AI_DRAFT_INVALID("0050023",
        HttpStatus.BAD_GATEWAY,
        "AI 未返回有效的配置或脚本"),
    AI_MCP_INVALID("0050024",
        HttpStatus.BAD_REQUEST,
        "请检查 MCP 地址、凭证和已授权工具"),
    AI_MCP_UNAVAILABLE("0050025",
        HttpStatus.BAD_GATEWAY,
        "MCP 返回无效响应、请求被拒绝或超时"),
    AI_REPLAY_INVALID("0050027",
        HttpStatus.CONFLICT,
        "仅支持已审批的本机构建配方。请确认原任务仍失败且没有使用容器部署、动态脚本、私有 Git 凭证或 BuildKit"),
    AI_REPLAY_CONFLICT("0050028",
        HttpStatus.CONFLICT,
        "该建议已提交试构建或原任务已变化，请刷新历史记录"),
    AI_REPLAY_SENSITIVE("0050029",
        HttpStatus.BAD_REQUEST,
        "修复内容疑似包含凭证，请检查日志片段与配方"),
    AI_SKILL_INVALID("0050026",
        HttpStatus.BAD_REQUEST,
        "请检查 Skill 名称和说明内容");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

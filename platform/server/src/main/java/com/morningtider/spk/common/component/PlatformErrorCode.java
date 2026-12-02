package com.morningtider.spk.common.component;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 平台已定义的错误码、HTTP 状态与公开提示。
 */
@Getter
@AllArgsConstructor
public enum PlatformErrorCode implements ServiceCode {
    SPK_READ_FAILED(
        "0010001",
        HttpStatus.BAD_REQUEST,
        "安装包读取或格式检查失败"
    ),
    SPK_VERSION_CONFLICT(
        "0010002",
        HttpStatus.CONFLICT,
        "同版本同架构存在不同内容，请增加构建修订号"
    ),
    SPK_NOT_FOUND("0010003", HttpStatus.NOT_FOUND, "安装包不存在"),
    SPK_STATE_CONFLICT(
        "0010004",
        HttpStatus.CONFLICT,
        "安装包状态已变更，请刷新后重试"
    ),
    INVALID_ADMIN_PASSWORD(
        "0020001",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "ADMIN_PASSWORD 至少需要 12 个字符"
    ),
    INVALID_WORKER_PASSWORD(
        "0020002",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "SPK_WORKER_PASSWORD 必须为 64 位小写十六进制字符串"
    ),
    ADMIN_NEW_PASSWORD_INVALID(
        "0020003",
        HttpStatus.BAD_REQUEST,
        "新密码应与当前密码不同，至少 12 个字符且不超过 72 字节"
    ),
    ADMIN_CURRENT_PASSWORD_INVALID(
        "0020004",
        HttpStatus.BAD_REQUEST,
        "当前密码不正确"
    ),
    ADMIN_PASSWORD_CHANGED(
        "0020005",
        HttpStatus.CONFLICT,
        "密码已变更，请重新登录"
    ),
    ADMIN_SETUP_DENIED(
        "0020006",
        HttpStatus.FORBIDDEN,
        "首次注册未开放或初始化令牌不正确"
    ),
    ADMIN_SETUP_INPUT(
        "0020007",
        HttpStatus.BAD_REQUEST,
        "账号需为 3 至 64 位字母、数字或 ._-，密码至少 12 个字符且不超过 72 字节"
    ),
    ACCOUNT_ALREADY_EXISTS("0020008", HttpStatus.CONFLICT, "账号已存在"),
    UPSTREAM_INPUT(
        "0030001",
        HttpStatus.BAD_REQUEST,
        "请检查 GitHub 仓库地址及版本来源"
    ),
    UPSTREAM_NOT_FOUND(
        "0030002",
        HttpStatus.NOT_FOUND,
        "未找到可访问的上游仓库或引用"
    ),
    UPSTREAM_RATE_LIMITED(
        "0030003",
        HttpStatus.TOO_MANY_REQUESTS,
        "GitHub 请求额度已用尽，请稍后重试"
    ),
    UPSTREAM_UNAVAILABLE(
        "0030004",
        HttpStatus.BAD_GATEWAY,
        "GitHub 查询失败或未返回有效的提交"
    ),
    UPSTREAM_PROJECT_NAME(
        "0030005",
        HttpStatus.BAD_REQUEST,
        "项目名称不能为空或超过 120 个字符"
    ),
    UPSTREAM_PROJECT_NOT_FOUND(
        "0030006",
        HttpStatus.NOT_FOUND,
        "上游项目不存在"
    ),
    UPSTREAM_PROJECT_CHANGED(
        "0030007",
        HttpStatus.CONFLICT,
        "检测期间配置已修改，请重新检测"
    ),
    UPSTREAM_ASSET_UNAVAILABLE(
        "0030008",
        HttpStatus.BAD_GATEWAY,
        "无法读取发行附件或附件不符合导入要求"
    ),
    UPSTREAM_ASSET_CHANGED(
        "0030009",
        HttpStatus.CONFLICT,
        "发行候选或附件已变化，请重新检测"
    ),
    UPSTREAM_ASSET_INTEGRITY(
        "0030010",
        HttpStatus.BAD_GATEWAY,
        "发行附件大小或 SHA-256 与上游声明不符"
    ),
    BUILD_INPUT(
        "0040001",
        HttpStatus.BAD_REQUEST,
        "请提供已保存的项目、完整提交和固定镜像摘要"
    ),
    BUILD_CANDIDATE_CHANGED(
        "0040002",
        HttpStatus.CONFLICT,
        "项目候选已变化或尚未检测"
    ),
    BUILD_LEASE_LOST("0040003", HttpStatus.CONFLICT, "构建任务租约已失效"),
    BUILD_TASK_NOT_FOUND("0040004", HttpStatus.NOT_FOUND, "构建任务不存在"),
    BUILD_RETRY_CONFLICT(
        "0040005",
        HttpStatus.CONFLICT,
        "只有失败、超时或已取消的构建任务可以重试"
    ),
    BUILD_CANCEL_CONFLICT(
        "0040006",
        HttpStatus.CONFLICT,
        "只能取消尚未领取的构建任务"
    ),
    AI_PROVIDER_NOT_FOUND("0050001", HttpStatus.NOT_FOUND, "AI 服务未配置"),
    AI_PROVIDER_CONFIG(
        "0050002",
        HttpStatus.BAD_REQUEST,
        "AI 服务地址、模型或超时配置无效"
    ),
    AI_CREDENTIAL_MISSING("0050003", HttpStatus.CONFLICT, "AI 服务密钥未配置"),
    AI_PROVIDER_UNAVAILABLE(
        "0050004",
        HttpStatus.BAD_GATEWAY,
        "AI 服务未返回有效的模型列表"
    ),
    AI_SECRET_UNAVAILABLE(
        "0050005",
        HttpStatus.SERVICE_UNAVAILABLE,
        "AI 密钥加密配置不可用"
    ),
    AI_PROVIDER_DISABLED("0050006", HttpStatus.CONFLICT, "AI 服务已停用"),
    AI_ENDPOINT_CHANGED(
        "0050007",
        HttpStatus.BAD_REQUEST,
        "修改服务地址时，请同时填写新地址的 API Key"
    ),
    AI_CONFIG_CONFLICT(
        "0050008",
        HttpStatus.CONFLICT,
        "AI 服务配置已变化，请刷新后重试"
    ),
    AI_PROVIDER_TIMEOUT(
        "0050009",
        HttpStatus.GATEWAY_TIMEOUT,
        "AI 服务响应超时"
    ),
    EXTERNAL_CATALOG_INVALID(
        "0060001",
        HttpStatus.BAD_REQUEST,
        "第三方套件目录格式无效或超出预览限制"
    ),
    ACCESS_DENIED("403", HttpStatus.FORBIDDEN, "没有访问权限"),
    INTERNAL_ERROR("500", HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

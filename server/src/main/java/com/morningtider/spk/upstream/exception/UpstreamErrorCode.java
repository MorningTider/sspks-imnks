package com.morningtider.spk.upstream.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 上游版本模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum UpstreamErrorCode implements ServiceCode {
    UPSTREAM_INPUT("0030001",
        HttpStatus.BAD_REQUEST,
        "请检查 GitHub 仓库地址及版本来源"),
    UPSTREAM_NOT_FOUND("0030002",
        HttpStatus.NOT_FOUND,
        "未找到可访问的上游仓库或引用"),
    UPSTREAM_RATE_LIMITED("0030003",
        HttpStatus.TOO_MANY_REQUESTS,
        "GitHub 请求额度已用尽，请稍后重试"),
    UPSTREAM_UNAVAILABLE("0030004",
        HttpStatus.BAD_GATEWAY,
        "GitHub 查询失败或未返回有效的提交"),
    UPSTREAM_PROJECT_NAME("0030005",
        HttpStatus.BAD_REQUEST,
        "项目名称不能为空或超过 120 个字符"),
    UPSTREAM_PROJECT_NOT_FOUND("0030006",
        HttpStatus.NOT_FOUND,
        "上游项目不存在"),
    UPSTREAM_PROJECT_CHANGED("0030007",
        HttpStatus.CONFLICT,
        "检测期间配置已修改，请重新检测"),
    UPSTREAM_ASSET_UNAVAILABLE("0030008",
        HttpStatus.BAD_GATEWAY,
        "无法读取发行附件或附件不符合导入要求"),
    UPSTREAM_ASSET_CHANGED("0030009",
        HttpStatus.CONFLICT,
        "发行候选或附件已变化，请重新检测"),
    UPSTREAM_ASSET_INTEGRITY("0030010",
        HttpStatus.BAD_GATEWAY,
        "发行附件大小或 SHA-256 与上游声明不符"),
    UPSTREAM_INTERVAL_INVALID("0030011",
        HttpStatus.BAD_REQUEST,
        "项目检测间隔须在 0 至 10080 分钟之间"),
    UPSTREAM_TAG_SCAN_LIMIT("0030012",
        HttpStatus.BAD_GATEWAY,
        "仓库 Tag 数量超过自动检测上限，请使用指定 Tag"),
    GIT_CREDENTIAL_INVALID("0030013",
        HttpStatus.BAD_REQUEST,
        "Git 凭证配置无效"),
    GIT_CREDENTIAL_MISSING("0030014", HttpStatus.NOT_FOUND, "Git 凭证不存在"),
    GIT_CREDENTIAL_KEY_MISSING("0030015",
        HttpStatus.SERVICE_UNAVAILABLE,
        "Git 凭证加密密钥未配置"),
    GIT_CREDENTIAL_NAME_CONFLICT("0030016",
        HttpStatus.CONFLICT,
        "Git 凭证名称已存在"),
    GIT_CREDENTIAL_DISABLED("0030017", HttpStatus.CONFLICT, "Git 凭证已停用"),
    GIT_CREDENTIAL_ORIGIN_MISMATCH("0030018",
        HttpStatus.BAD_REQUEST,
        "Git 仓库与凭证来源不匹配"),
    GIT_CREDENTIAL_DECRYPT_FAILED("0030019",
        HttpStatus.SERVICE_UNAVAILABLE,
        "无法解密 Git 凭证"),
    GIT_REPOSITORY_INVALID("0030020",
        HttpStatus.BAD_REQUEST,
        "HTTPS Git 仓库地址、分支或 Tag 无效"),
    GIT_REPOSITORY_ORIGIN_DENIED("0030021",
        HttpStatus.FORBIDDEN,
        "Git 仓库来源未在服务器配置中启用"),
    GIT_REPOSITORY_LOOKUP_FAILED("0030022",
        HttpStatus.BAD_GATEWAY,
        "无法查询 Git 仓库，请检查地址和访问权限"),
    PACKAGE_METADATA_INVALID("0030023",
        HttpStatus.BAD_REQUEST,
        "请检查套件署名、公开链接或仓库内图标路径"),
    PACKAGE_ICON_INVALID("0030024",
        HttpStatus.BAD_REQUEST,
        "套件图标须为边长不超过 2048 像素、大小不超过 256 KiB 的 PNG 或 JPEG"),
    UPSTREAM_ANALYSIS_STORAGE("0030025",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "无法读取或保存仓库分析报告");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

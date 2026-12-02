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
        "仓库 Tag 数量超过自动检测上限，请使用指定 Tag");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

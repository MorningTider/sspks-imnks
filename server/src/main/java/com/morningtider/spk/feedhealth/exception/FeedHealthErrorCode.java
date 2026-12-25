package com.morningtider.spk.feedhealth.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 第三方公开源巡检的参数及并发错误。
 */
@Getter
@AllArgsConstructor
public enum FeedHealthErrorCode implements ServiceCode {
    DISABLED("0160001", HttpStatus.CONFLICT, "请先启用无令牌的第三方实时聚合"),
    INVALID("0160002",
        HttpStatus.BAD_REQUEST,
        "请检查完整机型标识，巡检间隔需为 0 或 15 至 10080 分钟"),
    CHANGED("0160003",
        HttpStatus.CONFLICT,
        "来源或巡检设置已变更，请刷新后重试"),
    BUSY("0160004",
        HttpStatus.CONFLICT,
        "此来源正在巡检或刚刚完成，请稍后刷新"),
    BUDGET("0160006",
        HttpStatus.BAD_REQUEST,
        "完整下载预算为 1 至 16384 MiB，填 0 恢复抽样"),
    STORAGE("0160005", HttpStatus.INTERNAL_SERVER_ERROR, "无法读写巡检结果");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

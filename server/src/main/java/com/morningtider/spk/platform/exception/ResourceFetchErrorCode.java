package com.morningtider.spk.platform.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 资源拉取策略的参数和继承错误。
 */
@Getter
@AllArgsConstructor
public enum ResourceFetchErrorCode implements ServiceCode {
    SCOPE_INVALID("0090006",
        HttpStatus.BAD_REQUEST,
        "请指定有效的项目，节点必须属于项目"),
    SCOPE_MISSING("0090007",
        HttpStatus.NOT_FOUND,
        "项目不存在，或流水线尚未保存该构建或脚本节点"),
    TIME_INVALID("0090008",
        HttpStatus.BAD_REQUEST,
        "低速等待不能超过 Git 时限，启用归档时两个时限合计不能超过 1020 秒"),
    CHILD_CONFLICT("0090009",
        HttpStatus.CONFLICT,
        "调整后会使下级策略的低速等待或归档时限超出预算，请先调整项目或节点的时限"),
    POLICY_INVALID("0090010",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "已保存的资源拉取设置无法解析");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

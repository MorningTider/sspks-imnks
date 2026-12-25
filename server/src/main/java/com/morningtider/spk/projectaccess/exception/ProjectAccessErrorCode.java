package com.morningtider.spk.projectaccess.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 成员空间错误。无权访问与资源不存在返回同一结果。
 */
@Getter
@AllArgsConstructor
public enum ProjectAccessErrorCode implements ServiceCode {
    DENIED("0190001", HttpStatus.FORBIDDEN, "当前账号无权执行此操作"),
    INVALID("0190002",
        HttpStatus.BAD_REQUEST,
        "请检查账号、角色、目标及确认选项"),
    CHANGED("0190003",
        HttpStatus.CONFLICT,
        "项目修订、草稿状态或摘要已变化，请刷新后重试"),
    TARGET("0190004", HttpStatus.BAD_REQUEST, "声明版本来源与目标项目不一致"),
    REVIEW("0190005",
        HttpStatus.BAD_REQUEST,
        "请确认审核结论，意见限 300 个字符且不能包含控制字符");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

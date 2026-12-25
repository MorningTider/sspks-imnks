package com.morningtider.spk.acceptance.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 自动验收的可公开错误。 */
@Getter
@AllArgsConstructor
public enum AcceptanceErrorCode implements ServiceCode {
    POLICY("0170001",
        HttpStatus.BAD_REQUEST,
        "请检查验收设备、基准版本、时限及检查规则"),
    DEVICE("0170002",
        HttpStatus.CONFLICT,
        "仅可使用已启用、已核对 SSH 指纹并配置凭证的测试设备，请核对设备组成员"),
    STALE("0170003",
        HttpStatus.CONFLICT,
        "验收任务、设备或运行状态已变更，请刷新后重试"),
    ARTIFACT("0170004",
        HttpStatus.CONFLICT,
        "候选 SPK 状态、来源或文件摘要不符合要求"),
    EVIDENCE("0170005",
        HttpStatus.CONFLICT,
        "实机验收证据缺失、过期、未通过或目标不匹配，禁止放行"),
    DENIED("0170006",
        HttpStatus.FORBIDDEN,
        "工作台管理员身份或验收目标确认失败"),
    MISSING("0170007", HttpStatus.NOT_FOUND, "未找到验收任务"),
    STORAGE("0170008",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "验收记录无法读取或保存"),
    BUSY("0170009",
        HttpStatus.CONFLICT,
        "此设备正在执行另一项验收，当前任务将继续等待");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

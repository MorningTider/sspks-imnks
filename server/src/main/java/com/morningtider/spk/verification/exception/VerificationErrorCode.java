package com.morningtider.spk.verification.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 通用验收的固定错误码，禁止在错误中返回工作区路径及应用输出。
 */
@Getter
@AllArgsConstructor
public enum VerificationErrorCode implements ServiceCode {
    PROJECT("0220001", HttpStatus.NOT_FOUND, "项目不存在或无权访问。"),
    CHANGED("0220002", HttpStatus.CONFLICT, "验收配置已改变，请刷新后重试。"),
    POLICY("0220003",
        HttpStatus.BAD_REQUEST,
        "验收配置无效，请核对字段、检查项、依赖版本与 AI 服务。"),
    TOOL("0220004",
        HttpStatus.SERVICE_UNAVAILABLE,
        "验收工具未就绪或执行异常，请检查本机验收环境。"),
    ARTIFACT("0220005",
        HttpStatus.CONFLICT,
        "该项目的安装包已不可用，请刷新后重试。"),
    EVIDENCE("0220007",
        HttpStatus.CONFLICT,
        "该制品缺少当前策略下有效的验收报告。请在「自动验收」重跑对应版本，通过后重新审批或重试节点。"),
    REPORT("0220008",
        HttpStatus.CONFLICT,
        "验收报告的范围、总状态或逐项结果与必检要求不符。请核对验收工具版本及当前策略后重验。"),
    TEMPLATE_MISSING("0220009",
        HttpStatus.NOT_FOUND,
        "无法找到指定的模板或项目修订。"),
    TEMPLATE_CHANGED("0220010",
        HttpStatus.CONFLICT,
        "模板版本或审批状态已改变，请刷新后重试。"),
    TEMPLATE_UNAPPROVED("0220011",
        HttpStatus.CONFLICT,
        "只能引用已通过审批的模板修订。"),
    TEMPLATE_OVERRIDE("0220012",
        HttpStatus.BAD_REQUEST,
        "引用模板时请保留必检项、依赖服务、接口步骤和升级要求。需要另行配置时请解除模板引用。"),
    MODULE_CONFLICT("0220013",
        HttpStatus.BAD_REQUEST,
        "验收模块冲突，请核对版本、同名检查、服务版本、入口和端口。组合模板不能再次作为模块。"),
    BUSY("0220006",
        HttpStatus.CONFLICT,
        "已有验收任务正在执行，请稍后查看报告。");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

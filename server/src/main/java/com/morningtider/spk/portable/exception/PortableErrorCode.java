package com.morningtider.spk.portable.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 工作流迁移与模板库的错误。
 */
@Getter
@AllArgsConstructor
public enum PortableErrorCode implements ServiceCode {
    MALFORMED("0180001",
        HttpStatus.BAD_REQUEST,
        "文件不是有效的 SSPKS 工作流声明，请检查格式、版本、引用及敏感信息"),
    FILE_TOO_LARGE("0180002",
        HttpStatus.BAD_REQUEST,
        "工作流声明限 256 KiB，请精简后再试"),
    UNCONFIGURED("0180003", HttpStatus.CONFLICT, "请先保存要导出的工作流"),
    INVALID_TEMPLATE("0180004",
        HttpStatus.BAD_REQUEST,
        "模板名称为 1 至 64 个字符，说明最多 500 个字符，不能含有凭据信息"),
    CHANGED("0180005",
        HttpStatus.CONFLICT,
        "模板、目标工作流或导出内容已变化，请刷新并重新预览"),
    NOT_FOUND("0180006", HttpStatus.NOT_FOUND, "模板版本或导入草稿不存在"),
    INVALID_BINDINGS("0180007",
        HttpStatus.BAD_REQUEST,
        "请检查绑定类型和缺失项，并重新预览"),
    RESOURCE_MISSING("0180008",
        HttpStatus.BAD_REQUEST,
        "目标资源已归档或不存在，请选择有效修订"),
    CREDENTIAL_MISSING("0180009",
        HttpStatus.BAD_REQUEST,
        "请先在目标项目绑定所需凭据，再确认使用目标项目配置"),
    DRAFT_EXPIRED("0180010",
        HttpStatus.CONFLICT,
        "目标项目配置或绑定资源发生变化，请重新导入");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

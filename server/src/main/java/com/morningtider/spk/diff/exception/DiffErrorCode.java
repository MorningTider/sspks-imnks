package com.morningtider.spk.diff.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 安装包对比的失败原因。 */
@Getter
@AllArgsConstructor
public enum DiffErrorCode implements ServiceCode {
    BASE_INVALID("0130001",
        HttpStatus.BAD_REQUEST,
        "请选择同一套件的另一份安装包"),
    LIMIT_EXCEEDED("0130002",
        HttpStatus.PAYLOAD_TOO_LARGE,
        "归档解压体积、条目数或路径大小超出对比上限"),
    FILE_INVALID("0130003",
        HttpStatus.UNPROCESSABLE_ENTITY,
        "无法安全读取安装包，请核对文件和归档格式"),
    ALREADY_RUNNING("0130004",
        HttpStatus.TOO_MANY_REQUESTS,
        "平台正在对比安装包，请稍后重试");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

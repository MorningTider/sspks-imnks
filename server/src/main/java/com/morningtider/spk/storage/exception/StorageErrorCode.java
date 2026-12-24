package com.morningtider.spk.storage.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 容量监控及预览错误码。 */
@Getter
@AllArgsConstructor
public enum StorageErrorCode implements ServiceCode {
    INVALID("0150001",
        HttpStatus.BAD_REQUEST,
        "容量阈值应为 0 至 1048576 之间的整数"),
    CONFLICT("0150002",
        HttpStatus.CONFLICT,
        "容量阈值已发生变化，请刷新后重试"),
    BUSY("0150003",
        HttpStatus.TOO_MANY_REQUESTS,
        "存储统计正在运行，请稍后刷新");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

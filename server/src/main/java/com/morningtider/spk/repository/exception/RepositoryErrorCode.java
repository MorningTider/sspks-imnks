package com.morningtider.spk.repository.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 套件仓库管理错误码。
 */
@Getter
@AllArgsConstructor
public enum RepositoryErrorCode implements ServiceCode {
    RETENTION_POLICY_REQUIRED("0210001",
        HttpStatus.CONFLICT,
        "请先保存并启用当前套件的清理策略"),
    RETENTION_PREVIEW_STALE("0210002",
        HttpStatus.CONFLICT,
        "清理策略或待清理版本已变化，请刷新并重新预览"),
    RETENTION_RUNNING("0210003",
        HttpStatus.CONFLICT,
        "此套件正在清理，请稍后刷新");

    private final String code;
    private final HttpStatus status;
    private final String message;
}

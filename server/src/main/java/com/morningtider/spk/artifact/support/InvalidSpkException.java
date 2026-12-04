package com.morningtider.spk.artifact.support;

import java.io.IOException;
import java.io.Serial;

/**
 * SPK 校验发现的格式或兼容性错误。
 */
public class InvalidSpkException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 保存校验失败的具体原因。
     *
     * @param message 校验失败详情
     */
    public InvalidSpkException(String message) {
        super(message);
    }
}

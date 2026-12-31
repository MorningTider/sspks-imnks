package com.morningtider.spk.platform.dto;

import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;

/**
 * 单个生态的手动检测预算。与下载路由、Worker 构建时限分别维护。
 */
public record DependencyTimeout(long revision,
    int connectSeconds,
    int fileSeconds) {
    public static final DependencyTimeout DEFAULT = new DependencyTimeout(0,
        4,
        15);

    /**
     * 文件验证的总期限需要覆盖建连时间，避免耗尽后继续读数据。
     */
    public DependencyTimeout {
        if (revision < 0 ||
            revision == Long.MAX_VALUE ||
            connectSeconds < 1 ||
            connectSeconds > 30 ||
            fileSeconds < 5 ||
            fileSeconds > 300 ||
            fileSeconds < connectSeconds) throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_TIMEOUT_INVALID);
    }
}

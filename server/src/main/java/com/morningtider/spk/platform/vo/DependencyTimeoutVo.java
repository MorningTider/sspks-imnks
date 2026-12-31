package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.dto.DependencyTimeout;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

/**
 * 管理端保存检测时限时必须提供原修订，秒数不能隐式截断。
 */
public record DependencyTimeoutVo(@NotNull BigDecimal revision,
    @NotNull BigDecimal connectSeconds,
    @NotNull BigDecimal fileSeconds) {
    /**
     * 输出指定生态当前生效的时限。
     *
     * @param timeout 管理端的检测策略
     * @return 修订号及超时秒数
     */
    public static DependencyTimeoutVo from(DependencyTimeout timeout) {
        return new DependencyTimeoutVo(BigDecimal.valueOf(timeout.revision()),
            BigDecimal.valueOf(timeout.connectSeconds()),
            BigDecimal.valueOf(timeout.fileSeconds()));
    }

    /**
     * 核对修订和超时的整数范围。
     *
     * @return 已校验的策略
     */
    public DependencyTimeout request() {
        try {
            return new DependencyTimeout(revision.longValueExact(),
                connectSeconds.intValueExact(),
                fileSeconds.intValueExact());
        } catch (ArithmeticException invalid) {
            throw new ResourceFetchException(ResourceFetchErrorCode.DEPENDENCY_TIMEOUT_INVALID,
                invalid);
        }
    }
}

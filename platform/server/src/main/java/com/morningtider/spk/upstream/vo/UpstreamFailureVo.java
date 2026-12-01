package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamFailureDto;

/**
 * 管理端的检测失败记录。
 */
public record UpstreamFailureVo(
    String id,
    String errorCode,
    String message,
    String occurredAt
) {
    /**
     * 转换一条失败记录。
     *
     * @param failure 业务层失败记录
     * @return 管理端响应
     */
    public static UpstreamFailureVo from(UpstreamFailureDto failure) {
        return new UpstreamFailureVo(
            failure.id(),
            failure.errorCode(),
            failure.message(),
            failure.occurredAt()
        );
    }
}

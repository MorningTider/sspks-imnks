package com.morningtider.spk.artifact.vo;

import com.morningtider.spk.artifact.dto.SpkPublicationEventDto;

/**
 * 管理端展示的发布状态变更记录。
 */
public record SpkPublicationEventVo(
    String previousState,
    String newState,
    String actor,
    String occurredAt
) {
    /**
     * 转换单条审计记录。
     *
     * @param event 业务层审计记录
     * @return 管理端响应对象
     */
    public static SpkPublicationEventVo from(SpkPublicationEventDto event) {
        return new SpkPublicationEventVo(
            event.previousState(),
            event.newState(),
            event.actor(),
            event.occurredAt()
        );
    }
}

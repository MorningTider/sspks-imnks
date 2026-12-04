package com.morningtider.spk.platform.vo;

import java.util.List;

/**
 * 管理员已查看的事件列表。
 */
public record PlatformEventReadRequest(List<Event> events) {
    /**
     * 事件在分类中的唯一标识。
     */
    public record Event(String id, String category) {}
}

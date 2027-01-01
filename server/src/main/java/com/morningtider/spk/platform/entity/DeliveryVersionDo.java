package com.morningtider.spk.platform.entity;

/**
 * 项目最近的上游观察、复核保护及同批次重发运行的状态。
 */
public record DeliveryVersionDo(String project,
    String name,
    String currentRef,
    String highestRef,
    String status,
    String reason,
    Long checkedAt,
    boolean held,
    String runState) {
    /**
     * 当前仍在发布且关联到项目运行的套件版本。
     */
    public record Publication(String project, String version) {}
}

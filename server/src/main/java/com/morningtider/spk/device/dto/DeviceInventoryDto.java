package com.morningtider.spk.device.dto;

/**
 * 只读采集后返回的实际目标和完整快照。
 */
public record DeviceInventoryDto(String host, DeviceSnapshotDto snapshot) {}

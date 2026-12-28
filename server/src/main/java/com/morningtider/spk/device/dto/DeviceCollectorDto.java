package com.morningtider.spk.device.dto;

/**
 * 受管采集脚本与当前发行包的比对结果。
 *
 * @param state 比对或升级状态
 * @param sha256 平台内置脚本的完整摘要
 * @param snapshotAt 设备最后一次提交完整清单的时间
 */
public record DeviceCollectorDto(State state, String sha256, Long snapshotAt) {
    /** 只有设备已确认上报并且平台读到新清单时才返回 UPDATED。 */
    public enum State {
        CURRENT,
        UPDATE_AVAILABLE,
        UPDATED,
    }
}

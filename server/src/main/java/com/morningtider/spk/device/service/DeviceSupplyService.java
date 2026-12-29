package com.morningtider.spk.device.service;

import com.morningtider.spk.device.dto.DeviceSupplyDto;

/** 按登记设备最近的快照预测正式源与历史版本切换结果。 */
public interface DeviceSupplyService {
    /**
     * 只读查询本地供源，不刷新设备、不请求第三方源、不执行回退。
     *
     * @param deviceId 已采集设备
     * @param artifactId 选择的历史制品
     * @return 本地供源及全局影响
     */
    DeviceSupplyDto preview(String deviceId, String artifactId);

    /**
     * 按指定设备实际机型和固件计算全局供源恢复范围。
     *
     * @param deviceId 已采集设备
     * @param artifactId 历史制品
     * @return 包含变更确认标识的预览
     */
    DeviceSupplyDto devicePreview(String deviceId, String artifactId);

    /**
     * 仅对管理员已确认的设备快照、版本及影响范围执行供源恢复。
     *
     * @param deviceId 已采集设备
     * @param artifactId 历史制品
     * @param confirmation 最近一次预览的变更标识
     * @param actor 操作人
     */
    void rollback(String deviceId,
        String artifactId,
        String confirmation,
        String actor);
}

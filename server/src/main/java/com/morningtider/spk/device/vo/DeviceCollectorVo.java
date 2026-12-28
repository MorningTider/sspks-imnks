package com.morningtider.spk.device.vo;

/**
 * 管理员检查或升级采集脚本的结果，不包含设备路径、命令输出或密钥。
 *
 * @param state 操作结果
 * @param sha256 平台内置采集脚本的 SHA-256
 * @param snapshotAt 最近完整清单的采集时间
 */
public record DeviceCollectorVo(String state, String sha256, Long snapshotAt) {}

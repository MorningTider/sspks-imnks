package com.morningtider.spk.device.dto;

import java.util.List;

/**
 * 已安装套件及能确认归属的 TCP 监听端口。
 */
public record DevicePackageDto(String packageId,
    String name,
    String version,
    String status,
    List<Integer> ports) {}

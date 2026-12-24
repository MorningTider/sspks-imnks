package com.morningtider.spk.preflight.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.preflight.dto.PreflightDto;
import java.util.List;

/** 设备供源对照和预检。所有设备操作均只读。 */
public interface PreflightService {
    /**
     * 读取最近一次快照对应的平台兼容版本。
     *
     * @param deviceId 群晖设备标识
     * @return 每个套件最高的正式版本
     */
    List<SpkArtifactDto> candidates(String deviceId);

    /**
     * 检验指定制品。先验证文件再同步目标，检查通过不会触发安装。
     *
     * @param deviceId 群晖设备标识
     * @param artifactId 制品标识
     * @return 含逐项原因的报告
     */
    PreflightDto check(String deviceId, String artifactId);

    /**
     * 读取已保存的设备历史报告。
     *
     * @param deviceId 群晖设备标识
     * @return 最近二十份报告
     */
    List<PreflightDto> recent(String deviceId);
}

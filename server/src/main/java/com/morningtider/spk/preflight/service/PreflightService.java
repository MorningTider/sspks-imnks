package com.morningtider.spk.preflight.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.preflight.dto.PreflightDto;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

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
    default PreflightDto check(String deviceId, String artifactId) {
        return check(deviceId, artifactId, Channel.SSH);
    }

    /** 选择独立的清单来源，预检期间不在两个通道间回退。 */
    enum Channel {
        SSH,
        AGENT,
    }

    /**
     * 指定只读采集通道，Agent 只读取已有心跳，不下发指令。
     *
     * @param deviceId 设备标识
     * @param artifactId 本次核验的制品
     * @param channel 清单来源
     * @return 对应一次采集的预检报告
     */
    PreflightDto check(String deviceId, String artifactId, Channel channel);

    /**
     * 测试机已授权时使用本次只读路径探针。
     *
     * @param deviceId 测试设备
     * @param artifactId 候选制品
     * @param probe 本次授权的相对路径检查
     * @return 升级报告
     */
    PreflightDto agentAcceptance(String deviceId,
        String artifactId,
        Function<List<String>, Map<String, String>> probe);

    /**
     * 读取已保存的设备历史报告。
     *
     * @param deviceId 群晖设备标识
     * @return 最近二十份报告
     */
    List<PreflightDto> recent(String deviceId);
}

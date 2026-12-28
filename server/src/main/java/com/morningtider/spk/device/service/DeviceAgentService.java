package com.morningtider.spk.device.service;

import com.morningtider.spk.device.dto.DeviceAgentPairDto;
import com.morningtider.spk.device.dto.DeviceAgentStatusDto;
import com.morningtider.spk.device.dto.DeviceCollectorDto;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.terminal.dto.TerminalDto.Authorization;
import java.util.List;

/**
 * Agent 只能主动提交自身状态，管理员显式采用后才投入预检。
 */
public interface DeviceAgentService {
    /**
     * 读取配对、心跳及采集状态。
     *
     * @param id 设备标识
     * @return 已脱敏状态
     */
    DeviceAgentStatusDto status(String id);

    /**
     * 对在线受管 Agent 检查脚本内容，或在授权后更新至平台内置版本。
     *
     * @param id 设备标识
     * @param actor 当前工作台账号
     * @param authorization 重新认证和目标确认
     * @param upgrade 是否允许替换有差异的脚本
     * @return 操作结果与清单时间
     */
    DeviceCollectorDto collector(String id,
        String actor,
        Authorization authorization,
        boolean upgrade);

    /**
     * 通过已信任的 SSH 连接配置采集程序，确认首次上报后才返回。
     *
     * @param id 设备标识
     * @param actor 当前工作台账号
     * @param authorization 重新认证和目标确认
     * @param repairEmpty 是否允许收紧现有空 Agent 目录的权限，仅适用于首次配置
     * @return 最新上报状态
     */
    DeviceAgentStatusDto setup(String id,
        String actor,
        Authorization authorization,
        boolean repairEmpty);

    /**
     * 为启用设备生成一次性配对码。
     *
     * @param id 设备标识
     * @return 码和过期时间
     */
    DeviceAgentPairDto issue(String id);

    /**
     * 撤销配对码、令牌及 Agent 快照。
     *
     * @param id 设备标识
     */
    void revoke(String id);

    /**
     * 显式采用已验证的新鲜快照，重复使用时不改变采样时间。
     *
     * @param id 设备标识
     * @return 采用后的设备清单
     */
    DeviceDto sync(String id);

    /**
     * 消费一次性配对码。
     *
     * @param id 设备标识
     * @param proof 配对码摘要
     * @param next 新令牌摘要
     */
    void pair(String id, String proof, String next);

    /**
     * 轮换当前 Agent 令牌。
     *
     * @param id 设备标识
     * @param proof 当前令牌摘要
     * @param next 新令牌摘要
     */
    void rotate(String id, String proof, String next);

    /**
     * 接收 Agent 心跳及可选的完整清单。上次同步仍为成功的 Agent 采集时，
     * 仅更新采样时间更晚的完整清单。连接重置、SSH 失败及验收期间需显式采用。
     *
     * @param id 设备标识
     * @param proof 当前令牌摘要
     * @param capabilities 当前支持的只读能力
     * @param capturedAt 采集时间
     * @param inventory 采集协议原文
     */
    void report(String id,
        String proof,
        List<String> capabilities,
        Long capturedAt,
        String inventory);
}

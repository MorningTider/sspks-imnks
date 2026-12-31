package com.morningtider.spk.platform.vo;

import com.morningtider.spk.platform.component.NetworkRoutes.Check;
import com.morningtider.spk.platform.dto.PlatformMonitorDto.Sample;
import java.util.List;

/**
 * 管理员可见的平台服务器监控数据。
 *
 * @param intervalSeconds 计划采样间隔（秒）
 * @param samples 最近一小时的样本，最新一条在末尾
 * @param proxyChecks 当前有效出口的最近一次后台检测，仅含代理标识和目标主机
 */
public record PlatformMonitorVo(int intervalSeconds,
    List<Sample> samples,
    List<Check> proxyChecks) {}

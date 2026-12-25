package com.morningtider.spk.channel.service;

import com.morningtider.spk.channel.dto.ChannelPlanDto;
import com.morningtider.spk.channel.dto.ChannelUpdateDto;
import java.util.List;

/**
 * 只变更渠道供源，不修改设备安装状态或公开目录。
 */
public interface ReleaseChannelService {
    /**
     * 查询已有订阅。
     *
     * @param packageId 套件标识
     * @return 已分配的设备及版本
     */
    List<ChannelPlanDto.Pin> list(String packageId);

    /**
     * 按分配批次检查灰度异常，最多对每批当前订阅执行一次已授权供源保护。
     */
    void guardReleases();

    /**
     * 展开设备组、校验权限与制品并给出影响范围。
     *
     * @param input 更新请求
     * @param actor 当前管理员
     * @return 预览结果
     */
    ChannelPlanDto preview(ChannelUpdateDto input, String actor);

    /**
     * 重新核实预览并原子应用。
     *
     * @param input 带有预览摘要的更新请求
     * @param actor 当前管理员
     * @return 已应用的结果和新签发的地址
     */
    ChannelPlanDto apply(ChannelUpdateDto input, String actor);
}

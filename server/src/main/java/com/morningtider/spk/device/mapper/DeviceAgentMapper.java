package com.morningtider.spk.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.device.entity.DeviceAgentDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 所有配对、换密和上报在写入时复核设备状态及当前凭证。
 */
@Mapper
public interface DeviceAgentMapper extends BaseMapper<DeviceAgentDo> {
    /**
     * 签发配对码，拒绝覆盖已绑定的 Agent。
     *
     * @param row 包含一次性摘要与到期时间的记录
     * @return 受影响行数
     */
    int issue(DeviceAgentDo row);

    /**
     * 仅撤销本次配置签发且未被消费的配对码。
     *
     * @param id 设备标识
     * @param digest 本次配对码摘要
     * @return 受影响行数
     */
    int cancelIssue(@Param("id") String id, @Param("digest") String digest);

    /**
     * 一次性消费配对码。
     *
     * @param row 配对码摘要、目标令牌摘要及当前时间
     * @return 受影响行数
     */
    int pair(DeviceAgentDo row);

    /**
     * 原子替换当前令牌摘要。
     *
     * @param id 设备标识
     * @param current 当前摘要
     * @param next 新摘要
     * @param now 轮换时间
     * @return 受影响行数
     */
    int rotate(@Param("id") String id,
        @Param("current") String current,
        @Param("next") String next,
        @Param("now") long now);

    /**
     * 只更新 Agent 心跳及独立快照。
     *
     * @param row 最新心跳
     * @return 受影响行数
     */
    int report(DeviceAgentDo row);

    /**
     * 判断配对码或设备凭证是否有效，解析上报正文前调用。
     *
     * @param id 设备标识
     * @param pairing 是否配对
     * @param digest 当前请求携带的凭证摘要
     * @param now 服务端时间
     * @return 身份是否可用
     */
    boolean valid(@Param("id") String id,
        @Param("pairing") boolean pairing,
        @Param("digest") String digest,
        @Param("now") long now);

    /**
     * 仅采用比设备上次同步和尝试时间都新的 Agent 快照。
     *
     * @param id 设备标识
     * @param earliest 最早允许的采集时间
     * @param now 服务端时间
     * @param automatic 是否由完整清单上报触发，仅允许刷新已采用的 Agent 数据
     * @return 受影响行数
     */
    int adopt(@Param("id") String id,
        @Param("earliest") long earliest,
        @Param("now") long now,
        @Param("automatic") boolean automatic);

    /**
     * 仅移除来自该 Agent 的已采用数据。
     *
     * @param id 设备标识
     * @return 清除的快照数
     */
    int clearAdopted(@Param("id") String id);
}

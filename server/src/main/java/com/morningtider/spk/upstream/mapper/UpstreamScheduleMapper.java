package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamScheduleDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 持久化项目检测周期并领取到期检查。
 */
@Mapper
public interface UpstreamScheduleMapper extends BaseMapper<UpstreamScheduleDo> {
    /**
     * 保存项目检测周期。
     *
     * @param id 项目标识
     * @param minutes 检测间隔分钟数
     */
    // prettier-ignore
    void saveInterval(@Param("id") String id
            , @Param("minutes") int minutes);

    /**
     * 按当前时间领取一个到期的项目检查。
     *
     * @param id 项目标识
     * @param now 当前 Unix 毫秒时间
     * @return 更新的记录数
     */
    // prettier-ignore
    int claim(@Param("id") String id
            , @Param("now") long now);
}

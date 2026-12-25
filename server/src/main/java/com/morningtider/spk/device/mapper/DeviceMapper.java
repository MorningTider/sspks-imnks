package com.morningtider.spk.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.device.entity.DeviceDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 按修订写入设备，防止迟到的同步覆盖已更改的配置或已停用的设备。
 */
@Mapper
public interface DeviceMapper extends BaseMapper<DeviceDo> {
    /**
     * 原子更新设备及快照，允许显式清空凭证。
     *
     * @param row 本次修订
     * @return 成功更新行数
     */
    int replaceRevision(DeviceDo row);

    /**
     * 只选择到期且已经完成绑定的设备。
     *
     * @param now 当前毫秒时间戳
     * @return 待同步的标识
     */
    List<String> due(@Param("now") long now);

    /**
     * 仅读取已启用设备的架构，不加载套件清单或连接凭证。
     *
     * @return 去重后的架构代号，空串表示有设备尚未同步或上次同步失败
     */
    List<String> enabledArchitectures();
}

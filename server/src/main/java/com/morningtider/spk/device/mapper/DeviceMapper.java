package com.morningtider.spk.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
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
     * 确认当前设备及同一主机指纹下的其他连接均未被验收占用。
     *
     * @param id 设备标识
     * @return 可发起采集脚本维护时为真
     */
    boolean availableForMaintenance(@Param("id") String id);

    /**
     * 同时核对配置修订和快照时间，避免较早读出的记录覆盖并发到达的 Agent 清单。
     *
     * @param row 本次修订
     * @param previousSyncAt 修改前的清单时间，空值表示此前没有快照
     * @return 成功更新行数
     */
    int replaceRevision(@Param("row") DeviceDo row,
        @Param("previousSyncAt") Long previousSyncAt);

    /**
     * 只选择到期、已经完成绑定且未被验收锁定的设备。
     *
     * @param now 当前毫秒时间戳
     * @return 待同步的标识
     */
    List<String> due(@Param("now") long now);

    /**
     * 轮询列表可能排队等待，连接前重新核对清单到期时间和验收锁。
     *
     * @param id 设备标识
     * @param now 当前毫秒时间戳
     * @return 此刻可自动采集的设备，否则为空
     */
    DeviceDo dueDevice(@Param("id") String id, @Param("now") long now);

    /**
     * 按原连接和修订提交 SSH 采集状态。失败时只记本次错误，保留并发到达的完整清单。
     *
     * @param row 保留原采样时间的连接及本次采集结果
     * @param now 本次采集结束时间
     * @param scheduled 是否需复核周期采集条件
     * @return 提交后的设备，条件不符时为空
     */
    DeviceDo finishSsh(@Param("row") DeviceDo row,
        @Param("now") long now,
        @Param("scheduled") boolean scheduled);

    /**
     * 仅读取已启用设备的架构，不加载套件清单或连接凭证。
     *
     * @return 去重后的架构代号，空串表示有设备尚未同步或上次同步失败
     */
    List<String> enabledArchitectures();

    /**
     * 查询启用设备的有效清单投影，不读取设备名称、连接参数或包列表。
     *
     * @param now 当前毫秒时间戳
     * @return 机型、架构和固件组合，缺测设备保留空项
     */
    List<DsmTarget.Profile> enabledTargets(@Param("now") long now);
}

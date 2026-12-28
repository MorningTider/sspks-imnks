package com.morningtider.spk.device.service;

import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceInputDto;
import com.morningtider.spk.device.dto.DeviceProbeDto;
import java.util.List;
import java.util.Map;

/**
 * 管理已登记的 NAS。设备身份确认和采集相互独立。
 */
public interface DeviceService {
    /**
     * 按名称列出所有设备及最近快照。
     *
     * @return 脱敏的设备信息
     */
    List<DeviceDto> list();

    /**
     * 按标识读取设备。
     *
     * @param id 设备标识
     * @return 脱敏的设备信息
     */
    DeviceDto get(String id);

    /**
     * 保存设备配置。
     *
     * @param id 编辑时指定的标识，新建时为空
     * @param input 配置及可选新凭证
     * @return 已保存的设备信息
     */
    DeviceDto save(String id, DeviceInputDto input);

    /**
     * 移除设备、快照及本地凭证。
     *
     * @param id 设备标识
     */
    void delete(String id);

    /**
     * 通过已信任的 SSH 连接只读检查 Agent 运行环境，不签发配对码。
     *
     * @param id 设备标识
     */
    void checkAgent(String id);

    /**
     * 测试连接，仅握手，不提交凭证。
     *
     * @param id 设备标识
     * @return 连接地址与主机指纹
     */
    DeviceProbeDto probe(String id);

    /**
     * 重新握手并保存管理员核对的指纹。
     *
     * @param id 设备标识
     * @param fingerprint 已核对的主机指纹
     * @return 完成绑定的设备
     */
    DeviceDto trust(String id, String fingerprint);

    /**
     * 用已核对的设备身份更新快照，失败时保留最近一次成功数据。
     *
     * @param id 设备标识
     * @return 设备信息，调用者使用快照前必须核实状态
     */
    DeviceDto sync(String id);

    /**
     * 仅当清单仍到期且没有实机验收占锁时执行后台 SSH 采集。
     *
     * @param id 轮询选中的设备标识
     */
    void syncIfDue(String id);

    /**
     * 只读核对指定套件数据根目录下的相对路径。
     *
     * @param id 设备标识
     * @param packageId 套件标识
     * @param paths 相对路径列表
     * @return 各路径的 DIRECTORY、FILE、MISSING、UNSAFE 或 UNKNOWN
     */
    Map<String, String> checkPaths(String id,
        String packageId,
        List<String> paths);
}

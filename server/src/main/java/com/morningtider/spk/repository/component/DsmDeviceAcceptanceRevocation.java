package com.morningtider.spk.repository.component;

import com.morningtider.spk.device.dto.DeviceAgentRevoked;
import com.morningtider.spk.device.dto.DeviceConnectionChanged;
import com.morningtider.spk.repository.mapper.DsmAcceptanceSourceMapper;
import jakarta.annotation.Resource;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 设备变更地址或凭据后不复用旧验收地址，即使下一台设备的机型相同。
 */
@Component
public class DsmDeviceAcceptanceRevocation {

    @Resource
    private DsmAcceptanceSourceMapper sources;

    /**
     * 解绑时永久撤销依赖该快照的地址，防止同型号设备重新配对后旧令牌恢复生效。
     *
     * @param change 已采用的 Agent 清单被清除
     */
    @EventListener
    public void onAgentRevoked(DeviceAgentRevoked change) {
        sources.revokeResetDevice(change.id());
    }

    /**
     * 仅连接重置和设备移除时作废验收地址，修改显示名称不影响原令牌。
     *
     * @param change 设备连接变更事件
     */
    @EventListener
    public void onChange(DeviceConnectionChanged change) {
        sources.revokeResetDevice(change.id());
    }
}

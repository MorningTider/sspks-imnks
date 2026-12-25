package com.morningtider.spk.acceptance.component;

import com.morningtider.spk.acceptance.entity.AcceptanceTaskDo;
import com.morningtider.spk.acceptance.mapper.AcceptanceTaskMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 补投实机异常事件，覆盖批量超时、服务重启复核和安装后检查失败。
 * 事件记录、投递入队和标记在同一事务，不携带设备地址、日志或凭据。
 */
@Component
public class AcceptanceAlerts {

    @Resource
    private AcceptanceTaskMapper tasks;

    @Resource
    private PlatformEventService events;

    /**
     * 每轮最多处理 32 条终态记录，不在设备操作的事务内发送。
     */
    @Transactional
    public void report() {
        for (AcceptanceTaskDo task : tasks.unreported()) {
            if (tasks.markReported(task.getId()) != 1) continue;
            String outcome = "REVIEW".equals(task.getState())
                ? "ACCEPTANCE_REVIEW"
                : "ACCEPTANCE_FAILED";
            events.record("OPERATIONS", task.getId(), outcome, null);
        }
    }
}

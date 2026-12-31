package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.component.PlatformProxyMonitor;
import com.morningtider.spk.platform.dto.PlatformMonitorDto;
import com.morningtider.spk.platform.service.DeliveryHealthService;
import com.morningtider.spk.platform.service.PlatformMonitorService;
import com.morningtider.spk.platform.vo.DeliveryHealthVo;
import com.morningtider.spk.platform.vo.PlatformMonitorVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台服务器资源监控，仅供管理员查询。
 */
@RestController
@RequestMapping("/api/admin/platform/monitor")
public class PlatformMonitorController {

    @Resource
    private DeliveryHealthService delivery;

    @Resource
    private PlatformMonitorService monitor;

    @Resource
    private PlatformProxyMonitor proxyMonitor;

    /** 查询调度、构建、发布及运行版本。 */
    @GetMapping("/delivery")
    public Result<DeliveryHealthVo> delivery() {
        return ResultUtils.success(new DeliveryHealthVo(delivery.read()));
    }

    /** 仅确认指定版本变更，保持既有发布条件。 */
    @PostMapping("/delivery/{project}/review/{token}")
    public Result<Boolean> review(@PathVariable String project,
        @PathVariable String token) {
        delivery.resolve(project, token);
        return ResultUtils.success(true);
    }

    /**
     * 读取当前平台实例的系统与 JVM 资源趋势。
     *
     * @return 采样间隔和近期样本
     */
    @GetMapping
    public Result<PlatformMonitorVo> recent() {
        PlatformMonitorDto snapshot = monitor.recent();
        return ResultUtils.success(new PlatformMonitorVo(snapshot.intervalSeconds(),
                snapshot.samples(),
                proxyMonitor.recent()));
    }
}

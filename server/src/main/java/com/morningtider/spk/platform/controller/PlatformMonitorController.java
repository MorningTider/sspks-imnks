package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.PlatformMonitorDto;
import com.morningtider.spk.platform.service.PlatformMonitorService;
import com.morningtider.spk.platform.vo.PlatformMonitorVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台服务器资源监控，仅供管理员查询。
 */
@RestController
@RequestMapping("/api/admin/platform/monitor")
public class PlatformMonitorController {

    @Resource
    private PlatformMonitorService monitor;

    /**
     * 读取当前平台实例的系统与 JVM 资源趋势。
     *
     * @return 采样间隔和近期样本
     */
    @GetMapping
    public Result<PlatformMonitorVo> recent() {
        PlatformMonitorDto snapshot = monitor.recent();
        return ResultUtils.success(new PlatformMonitorVo(snapshot.intervalSeconds(),
                snapshot.samples()));
    }
}

package com.morningtider.spk.preflight.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.preflight.dto.TestPlanDto;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.preflight.service.TestPlanService;
import com.morningtider.spk.preflight.vo.DependencyAvailabilityVo;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员按目标设备对照可用版本和建议安装顺序。
 */
@RestController
@RequestMapping("/api/admin/devices/{deviceId}/dependency-availability")
public class DependencyAvailabilityController {

    @Resource
    private DependencyAvailabilityService availability;

    @Resource
    private TestPlanService plans;

    /**
     * 生成隔离测试机安装清单。下载不代表授权设备执行。
     *
     * @param deviceId 测试设备
     * @param artifactId 候选制品
     * @return 含回退版本的限时清单
     */
    @PostMapping("/{artifactId}/test-plan")
    public Result<TestPlanDto> prepare(@PathVariable String deviceId,
        @PathVariable String artifactId) {
        return ResultUtils.success(plans.prepare(deviceId, artifactId));
    }

    /**
     * 读取设备已同步清单与实际可见目录，不调用 NAS 或安装任何套件。
     *
     * @param deviceId 目标设备标识
     * @param artifactId 候选制品标识
     * @return 依赖可用性和必需项阻断原因
     */
    @PostMapping("/{artifactId}")
    public Result<DependencyAvailabilityVo> check(@PathVariable String deviceId,
        @PathVariable String artifactId) {
        return ResultUtils.success(DependencyAvailabilityVo.from(availability.inspect(deviceId, artifactId)));
    }
}

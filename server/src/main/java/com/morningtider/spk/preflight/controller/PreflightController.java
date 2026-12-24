package com.morningtider.spk.preflight.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.preflight.dto.PreflightDto;
import com.morningtider.spk.preflight.service.PreflightService;
import com.morningtider.spk.preflight.vo.PreflightVo;
import com.morningtider.spk.preflight.vo.PreflightVo.Candidate;
import com.morningtider.spk.preflight.vo.PreflightVo.Item;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理员按设备检查已安装版本与平台兼容制品。 */
@RestController
@RequestMapping("/api/admin/devices/{deviceId}")
public class PreflightController {

    @Resource
    private PreflightService preflight;

    /**
     * 读取平台正式版候选，不连接设备。
     *
     * @param deviceId 设备标识
     * @return 匹配版本清单
     */
    @GetMapping("/candidates")
    public Result<List<Candidate>> candidates(@PathVariable String deviceId) {
        return ResultUtils.success(preflight
                .candidates(deviceId)
                .stream()
                .map(a ->
                    new Candidate(a.getId(),
                        a.getPackageId(),
                        a.getDisplayName(),
                        a.getVersion(),
                        a.getSha256()))
                .toList());
    }

    /**
     * 重新采集设备并预检。
     *
     * @param deviceId 设备标识
     * @param artifactId 候选制品
     * @param channel 清单来源，默认使用 SSH
     * @return 本次预检报告
     */
    @PostMapping("/preflight/{artifactId}")
    public Result<PreflightVo> check(@PathVariable String deviceId,
        @PathVariable String artifactId,
        @RequestParam(defaultValue = "SSH") PreflightService.Channel channel) {
        return ResultUtils.success(view(preflight.check(deviceId, artifactId, channel)));
    }

    /**
     * 查询设备最近二十次预检。
     *
     * @param deviceId 设备标识
     * @return 最近报告
     */
    @GetMapping("/preflight")
    public Result<List<PreflightVo>> recent(@PathVariable String deviceId) {
        return ResultUtils.success(preflight.recent(deviceId).stream().map(this::view).toList());
    }

    private PreflightVo view(PreflightDto report) {
        return new PreflightVo(report.deviceId(),
            report.packageId(),
            report.version(),
            report.sha256(),
            report.revisionId(),
            report.checkedAt(),
            report.sampledAt(),
            report.verdict().name(),
            report
                .checks()
                .stream()
                .map(c ->
                    new Item(c.item(),
                        c.expected(),
                        c.actual(),
                        c.verdict().name()))
                .toList());
    }
}

package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.vo.PlatformHealthVo;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台状态接口。
 */
@RestController
@RequestMapping("/api")
public class PlatformController {

    /**
     * 查询平台健康状态。
     *
     * @return 服务状态、目标机型及 DSM 验证状态
     */
    @GetMapping("/health")
    public Result<PlatformHealthVo> health() {
        return ResultUtils.success(
            new PlatformHealthVo("UP", "DS920+", "UNCONFIRMED")
        );
    }
}

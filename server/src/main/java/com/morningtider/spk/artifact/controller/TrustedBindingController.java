package com.morningtider.spk.artifact.controller;

import com.morningtider.spk.artifact.component.SpkUpgradeRelease;
import com.morningtider.spk.artifact.vo.TrustedBindingVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供管理员区分部署强制检查与可编辑项目策略。
 */
@RestController
@RequestMapping("/api/admin/verification-bindings")
public class TrustedBindingController {

    @Resource
    private SpkUpgradeRelease release;

    /**
     * 列出当前平台进程实际加载的附加检查，不访问项目或设备。
     *
     * @return 按套件 ID 排序的验收绑定摘要
     */
    @GetMapping
    public Result<List<TrustedBindingVo>> list() {
        return ResultUtils.success(release.bindings().stream().map(TrustedBindingVo::from).toList());
    }
}

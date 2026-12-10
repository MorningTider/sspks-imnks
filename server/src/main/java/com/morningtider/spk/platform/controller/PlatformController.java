package com.morningtider.spk.platform.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.PlatformSettingsDto;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.vo.PlatformHealthVo;
import com.morningtider.spk.platform.vo.PlatformSettingsVo;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台健康状态与管理员部署设置接口。
 */
@RestController
@RequestMapping("/api")
public class PlatformController {

    @Resource
    private PlatformSettingsService platformSettingsService;

    /** 读取源码拉取策略。 */
    @GetMapping("/admin/platform/settings/git-fetch")
    public Result<GitFetchSettings> gitFetch() {
        return ResultUtils.success(platformSettingsService.gitFetch());
    }

    /** 更新 Worker 下次领取任务时使用的策略。 */
    @PutMapping("/admin/platform/settings/git-fetch")
    public Result<Void> saveGitFetch(@Valid @RequestBody GitFetchSettings settings) {
        platformSettingsService.saveGitFetch(settings);
        return ResultUtils.success();
    }

    @Value("${SPK_TARGET_DSM:UNCONFIRMED}")
    private String targetDsm;

    /**
     * 获取管理员可见的当前部署设置。
     *
     * @return 生效的公开源地址、存储目录和上传限制
     */
    @GetMapping("/admin/platform/settings")
    public Result<PlatformSettingsVo> settings() {
        PlatformSettingsDto settings = platformSettingsService.settings();
        return ResultUtils.success(new PlatformSettingsVo(settings.publicBaseUrl(),
                settings.storageDirectory(),
                settings.maxFileBytes(),
                settings.maxRequestBytes(),
                settings.archiveRecoveryDays()));
    }

    /**
     * 查询平台健康状态。
     *
     * @return 服务状态、目标机型及 DSM 验证状态
     */
    @GetMapping("/health")
    public Result<PlatformHealthVo> health() {
        return ResultUtils.success(new PlatformHealthVo("UP", "DS920+", targetDsm));
    }
}

package com.morningtider.spk.build.controller;

import com.morningtider.spk.artifact.vo.PublicationTargetVo;
import com.morningtider.spk.build.dto.BuildAutomationDto;
import com.morningtider.spk.build.service.BuildAutomationService;
import com.morningtider.spk.build.vo.BuildAutomationRequest;
import com.morningtider.spk.build.vo.BuildAutomationVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 上游项目的自动构建策略接口。
 */
@RestController
@RequestMapping("/api/admin/builds/projects/{project}/automation")
public class BuildAutomationController {

    @Resource
    private BuildAutomationService automation;

    /**
     * 读取项目策略。
     *
     * @param project 项目标识
     * @return 当前策略
     */
    @GetMapping
    public Result<BuildAutomationVo> settings(@PathVariable String project) {
        return ResultUtils.success(toVo(automation.settings(project)));
    }

    /**
     * 更新项目策略。
     *
     * @param project 项目标识
     * @param request 自动构建配置
     * @return 更新后的策略
     */
    @PutMapping
    public Result<BuildAutomationVo> save(@PathVariable String project,
        @RequestBody BuildAutomationRequest request) {
        BuildAutomationDto input = new BuildAutomationDto(request.enabled(),
            request.pipelineRevisionId(),
            request.versionBase(),
            request.nextRevision(),
            request.publishFirmware(),
            request.buildFirstCandidate(),
            request.keepLatestQueued(),
            PublicationTargetVo.toDto(request.publishTarget()));
        return ResultUtils.success(toVo(automation.save(project,
                    input,
                    request.redistributionConfirmed())));
    }

    private BuildAutomationVo toVo(BuildAutomationDto dto) {
        return new BuildAutomationVo(dto.enabled(),
            dto.pipelineRevisionId(),
            dto.versionBase(),
            dto.nextRevision(),
            dto.publishFirmware(),
            dto.buildFirstCandidate(),
            dto.keepLatestQueued(),
            PublicationTargetVo.from(dto.publishTarget()));
    }
}

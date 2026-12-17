package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildPackageIconDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.vo.BuildPipelineRequest;
import com.morningtider.spk.build.vo.BuildPipelineVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理项目的构建流水线修订。
 */
@RestController
@RequestMapping("/api/admin/builds/projects/{projectId}/pipelines")
public class BuildPipelineController {

    @Resource
    private BuildPipelineService pipelineService;

    /**
     * 创建流水线草稿。
     *
     * @param projectId 项目标识
     * @param request 待保存的配置
     * @return 新修订
     */
    // prettier-ignore
    @PostMapping
    public Result<BuildPipelineVo> create(@PathVariable String projectId
            , @RequestBody BuildPipelineRequest request) {
        BuildPipelineDto draft = new BuildPipelineDto(null,
            projectId, request.template(), request.image(), request.workDirectory(),
            request.artifactPath(), request.packageInfo(), request.serviceScript(), null, request.preUpgrade(), request.postUpgrade(), request.packageStep(), request.schemaVersion(),
            request.stages() == null ? List.of() : request.stages().stream().map(stage -> stage == null ? null :
                new BuildPipelineStageDto(stage.name(), stage.image(), stage.workDirectory(), stage.command(),
                    stage.artifactPath(), stage.executor(), stage.stepKey(), stage.inputSteps(), stage.dependencyArchiveSha256(), stage.dependencyInput(),stage.timeoutSeconds(),stage.cpuPercent(),stage.memoryMiB(),stage.pids(),stage.tmpMiB(),stage.fileMiB())).toList(), null, request.payloadIconPath(), null);
        BuildPipelineRequest.PackageIcon icon = request.packageIcon();
        BuildPackageIconDto selection = icon == null
            ? null
            : new BuildPackageIconDto(icon.mode(), icon.upload(), icon.revisionId());
        return ResultUtils.success(BuildPipelineVo.from(pipelineService.create(projectId, draft, selection)));
    }

    /**
     * 查询近期流水线修订。
     *
     * @param projectId 项目标识
     * @return 修订及审批状态
     */
    @GetMapping
    public Result<List<BuildPipelineVo>> list(@PathVariable String projectId) {
        return ResultUtils.success(pipelineService
                .list(projectId)
                .stream()
                .map(BuildPipelineVo::from)
                .toList());
    }

    /**
     * 审批一份已保存的流水线。
     *
     * @param projectId 项目标识
     * @param id 修订标识
     * @param principal 当前管理员
     * @return 已审批修订
     */
    // prettier-ignore
    @PostMapping("/{id}/approve")
    public Result<BuildPipelineVo> approve(@PathVariable String projectId
            , @PathVariable String id
            , Principal principal) {
        return ResultUtils.success(BuildPipelineVo.from(pipelineService.approve(projectId, id, principal.getName())));
    }
}

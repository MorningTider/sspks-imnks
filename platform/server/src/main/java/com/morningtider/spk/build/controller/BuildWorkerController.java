package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.vo.BuildClaimVo;
import com.morningtider.spk.build.vo.BuildPipelineVo;
import com.morningtider.spk.build.vo.BuildTaskVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 独立构建 Worker 的任务领取及回传接口。
 */
@RestController
@RequestMapping("/api/worker/builds")
public class BuildWorkerController {

    @Resource
    private BuildTaskService buildTaskService;

    /**
     * 领取一个排队的构建任务。
     *
     * @param platformPipeline Worker 是否支持平台管理的流水线
     * @param spkVersionOverride Worker 是否支持任务指定的 SPK 版本
     * @param upgradeHooks Worker 是否支持自定义升级脚本
     * @return 任务与租约，队列为空时返回空数据
     */
    // prettier-ignore
    @PostMapping("/claim")
    public Result<BuildClaimVo> claim(@RequestParam(defaultValue = "false") boolean platformPipeline
            , @RequestParam(defaultValue = "false") boolean spkVersionOverride
            , @RequestParam(defaultValue = "false") boolean upgradeHooks) {
        BuildClaimDto claim = buildTaskService.claim(platformPipeline, spkVersionOverride, upgradeHooks);
        return ResultUtils.success(claim == null
                ? null
                : new BuildClaimVo(BuildTaskVo.from(claim.task()),
                      claim.leaseId(),
                      claim.leaseUntil(),
                      claim.pipeline() == null
                          ? null
                          : BuildPipelineVo.from(claim.pipeline()),
                      claim.packageVersion()));
    }

    /**
     * 回传构建结果，上传的 SPK 交由平台校验。
     *
     * @param id 任务标识
     * @param leaseId 领取时返回的标识
     * @param failureStage 失败阶段，旧 Worker 可省略
     * @param recipeSha256 配方摘要，旧 Worker 可省略
     * @param file 成功时上传的 SPK，失败时省略
     * @return 已结束的任务
     * @throws Exception 产物校验或存储失败
     */
    // prettier-ignore
    @PostMapping("/{id}/finish")
    public Result<BuildTaskVo> finish(@PathVariable String id
            , @RequestParam String leaseId
            , @RequestParam(required = false) String recipeSha256
            , @RequestParam(required = false) String failureStage
            , @RequestParam(required = false) MultipartFile file) throws Exception {
        return ResultUtils.success(BuildTaskVo.from(buildTaskService.finish(id, leaseId, recipeSha256, failureStage, file)));
    }
}

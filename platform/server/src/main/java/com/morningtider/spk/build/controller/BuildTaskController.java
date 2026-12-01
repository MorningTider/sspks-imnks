package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.vo.BuildClaimVo;
import com.morningtider.spk.build.vo.BuildTaskRequest;
import com.morningtider.spk.build.vo.BuildTaskVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理端构建队列接口。
 */
@RestController
@RequestMapping("/api/admin/builds")
public class BuildTaskController {

    @Resource
    private BuildTaskService buildTaskService;

    /**
     * 提交一个已检测版本的构建任务。
     *
     * @param request 项目、提交及镜像
     * @return 队列中的构建任务
     */
    @PostMapping
    public Result<BuildTaskVo> enqueue(@RequestBody BuildTaskRequest request) {
        return ResultUtils.success(
            BuildTaskVo.from(
                buildTaskService.enqueue(
                    request.projectId(),
                    request.commitSha(),
                    request.image()
                )
            )
        );
    }

    /**
     * 查询最近的构建任务。
     *
     * @return 最近任务及当前状态
     */
    @GetMapping
    public Result<List<BuildTaskVo>> recent() {
        return ResultUtils.success(
            buildTaskService.recent().stream().map(BuildTaskVo::from).toList()
        );
    }

    /**
     * 领取一个排队的构建任务。
     *
     * @return 任务与租约，队列为空时返回空数据
     */
    @PostMapping("/claim")
    public Result<BuildClaimVo> claim() {
        BuildClaimDto claim = buildTaskService.claim();
        return ResultUtils.success(
            claim == null
                ? null
                : new BuildClaimVo(
                      BuildTaskVo.from(claim.task()),
                      claim.leaseId(),
                      claim.leaseUntil()
                  )
        );
    }

    /**
     * 回传构建结果，上传的 SPK 交由平台校验。
     *
     * @param id 任务标识
     * @param leaseId 领取时返回的标识
     * @param file 成功时上传的 SPK，失败时省略
     * @return 已结束的任务
     * @throws Exception 产物校验或存储失败
     */
    // prettier-ignore
    @PostMapping("/{id}/finish")
    public Result<BuildTaskVo> finish(@PathVariable String id
            , @RequestParam String leaseId
            , @RequestParam(required = false) MultipartFile file) throws Exception {
        return ResultUtils.success(BuildTaskVo.from(buildTaskService.finish(id, leaseId, file)));
    }
}

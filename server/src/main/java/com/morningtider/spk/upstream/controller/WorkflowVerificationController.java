package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.service.WorkflowVerificationService;
import com.morningtider.spk.upstream.service.WorkflowVerificationService.Started;
import com.morningtider.spk.upstream.vo.UpstreamWorkflowVo.Run;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员自动接入公开源码的验证流水线。请求不接受脚本、镜像或凭证。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects")
public class WorkflowVerificationController {

    @Resource
    private WorkflowVerificationService verification;

    /** 仅接受公开仓库地址。 */
    public record Source(String repository) {}

    /** 新项目和首轮运行。 */
    public record Created(String projectId, Run run) {}

    /**
     * 新建项目并启动验证。
     *
     * @param source 公开源码仓库
     * @param principal 已登录的管理员
     * @return 新项目和运行记录
     */
    @PostMapping("/auto-verify")
    public Result<Created> create(@RequestBody Source source,
        Principal principal) {
        Started started = verification.create(source.repository(),
            principal.getName());
        return ResultUtils.success(new Created(started.projectId(), Run.from(started.run())));
    }

    /**
     * 为未配置编排的项目启动自动验证。
     *
     * @param projectId 目标项目
     * @param principal 已登录的管理员
     * @return 首轮运行
     */
    @PostMapping("/{projectId}/workflow/auto-verify")
    public Result<Run> enable(@PathVariable String projectId,
        Principal principal) {
        return ResultUtils.success(Run.from(verification.enable(projectId, principal.getName())));
    }
}

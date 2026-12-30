package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.toolchain.RunnerDirectory;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import jakarta.annotation.Resource;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理当前项目的新任务可以使用的环境，不能修改已排队的任务。 */
@RestController
@RequestMapping("/api/admin/toolchains/projects/{projectId}/environment")
public class BuildEnvironmentController {

    @Resource
    private BuildEnvironmentService service;

    @Resource
    private RunnerDirectory directory;

    /**
     * 查看共享的可信工具目录。
     *
     * @param projectId 已接入项目标识
     * @return 当前授权下可用的版本数量和同步状态
     */
    @GetMapping("/directory")
    public Result<RunnerDirectory.Status> status(@PathVariable String projectId) {
        service.read(projectId);
        return ResultUtils.success(directory.status());
    }

    /**
     * 在后台强制刷新可信工具目录。
     *
     * @param projectId 已接入项目标识
     * @return 刷新进度
     */
    @PostMapping("/directory")
    public Result<RunnerDirectory.Status> synchronize(@PathVariable String projectId) {
        service.read(projectId);
        directory.start(true);
        return ResultUtils.success(directory.status());
    }

    /** 管理员可读写的项目环境授权。 */
    public record Policy(long revision,
        boolean enabled,
        String baseImage,
        List<String> candidates,
        boolean generate,
        BuildEnvironmentPlan.Catalog catalog) {
        static Policy from(BuildEnvironmentPlan plan) {
            return new Policy(plan.revision(),
                plan.enabled(),
                plan.baseImage(),
                plan.candidates(),
                plan.generate(),
                plan.catalog());
        }
    }

    /**
     * 查看项目授权。
     *
     * @param projectId 已接入项目标识
     * @return 当前修订，未设置时默认关闭
     */
    @GetMapping
    public Result<Policy> read(@PathVariable String projectId) {
        return ResultUtils.success(Policy.from(service.read(projectId)));
    }

    /**
     * 按当前修订更新授权。
     *
     * @param projectId 已接入项目标识
     * @param change 目标环境及来源
     * @param principal 当前管理员
     * @return 保存后的修订
     */
    @PutMapping
    public Result<Policy> save(@PathVariable String projectId,
        @RequestBody Policy change,
        Principal principal) {
        return ResultUtils.success(Policy.from(service.save(projectId,
                    new BuildEnvironmentPlan(change.revision(),
                        change.enabled(),
                        change.baseImage(),
                        change.candidates(),
                        change.generate(),
                        change.catalog()),
                    principal.getName())));
    }
}

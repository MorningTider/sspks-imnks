package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.build.vo.BuildPipelineVo;
import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.RecipeGrantDto;
import com.morningtider.spk.upstream.service.RecipeGrantService;
import com.morningtider.spk.upstream.vo.RecipeGrantVo;
import jakarta.annotation.Resource;
import java.security.Principal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员管理完整配方的接入范围。此处的操作不启动流水线。
 */
@RestController
@RequestMapping("/api/admin/upstream/projects/{project}/workflow/recipe-grants")
public class RecipeGrantController {

    @Resource
    private RecipeGrantService grants;

    /**
     * 查看当前项目的有效授权及已发布版本。
     *
     * @param project 当前项目标识
     * @return 当前范围内的授权与版本
     */
    @GetMapping
    public Result<RecipeGrantVo> list(@PathVariable String project) {
        return ResultUtils.success(RecipeGrantVo.from(grants.list(project)));
    }

    /**
     * 授权一个项目或相同的 Git 组织复用指定版本。
     *
     * @param project 当前项目标识
     * @param request 已发布版本及目标范围
     * @param principal 已登录的管理员
     * @return 更新后的可见授权
     */
    @PostMapping
    public Result<RecipeGrantVo> grant(@PathVariable String project,
        @RequestBody RecipeGrantDto.Request request,
        Principal principal) {
        grants.grant(project, request, principal.getName());
        return list(project);
    }

    /**
     * 收回尚未应用的授权，保留已接入项目的独立修订。
     *
     * @param project 当前项目标识
     * @param id 记录标识
     * @return 撤销后的可见授权
     */
    @DeleteMapping("/{id}")
    public Result<RecipeGrantVo> revoke(@PathVariable String project,
        @PathVariable String id) {
        grants.revoke(project, id);
        return list(project);
    }

    /**
     * 从目标项目查看已获授权的精确版本。
     *
     * @param project 当前项目标识
     * @param id 记录标识
     * @return 只读来源配方
     */
    @GetMapping("/{id}")
    public Result<BuildPipelineVo> preview(@PathVariable String project,
        @PathVariable String id) {
        return ResultUtils.success(BuildPipelineVo.from(grants.preview(project, id)));
    }
}

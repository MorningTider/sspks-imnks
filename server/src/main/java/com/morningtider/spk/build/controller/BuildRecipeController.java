package com.morningtider.spk.build.controller;

import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.vo.BuildRecipeConfigurationVo;
import com.morningtider.spk.build.vo.BuildRecipePublishRequest;
import com.morningtider.spk.build.vo.BuildRecipeVersionVo;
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
 * 管理供多个项目复用的构建配方及其发布版本。
 */
@RestController
@RequestMapping("/api/admin/builds/recipes")
public class BuildRecipeController {

    @Resource
    private BuildPipelineService pipelines;

    /**
     * 查询已发布的配方版本。
     *
     * @return 按配方标识和版本排序的目录
     */
    @GetMapping
    public Result<List<BuildRecipeVersionVo>> list() {
        return ResultUtils.success(pipelines
                .listRecipes()
                .stream()
                .map(BuildRecipeVersionVo::from)
                .toList());
    }

    /**
     * 从指定的已审批修订发布一份配方。
     *
     * @param request 配方和来源标识
     * @param principal 当前管理员
     * @return 已发布的配方版本
     */
    // prettier-ignore
    @PostMapping
    public Result<BuildRecipeVersionVo> publish(@RequestBody BuildRecipePublishRequest request
            , Principal principal) {
        return ResultUtils.success(BuildRecipeVersionVo.from(pipelines.publishRecipe(request.recipeKey(), request.projectId(), request.revisionId(), principal.getName())));
    }

    /**
     * 读取指定配方版本的构建步骤和组包来源。
     *
     * @param key 配方标识
     * @param version 发布版本
     * @return 可带入项目草稿的配置
     */
    // prettier-ignore
    @GetMapping("/{key}/{version}")
    public Result<BuildRecipeConfigurationVo> configuration(@PathVariable String key
            , @PathVariable int version) {
        return ResultUtils.success(BuildRecipeConfigurationVo.from(pipelines.recipeConfiguration(key, version)));
    }
}

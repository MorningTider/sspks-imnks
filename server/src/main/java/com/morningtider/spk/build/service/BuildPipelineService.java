package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildPackageIconDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildRecipeVersionDto;
import java.util.List;

/**
 * 保存、读取和审批项目的构建流水线。
 */
public interface BuildPipelineService {
    /**
     * 创建新的不可变流水线修订。
     *
     * @param projectId 项目标识
     * @param request 构建模板及套件配置
     * @return 保存的草稿
     */
    default BuildPipelineDto create(String projectId,
        BuildPipelineDto request) {
        return create(projectId, request, null);
    }

    /**
     * 创建流水线修订并固定打包节点选择的图标。
     *
     * @param projectId 项目标识
     * @param request 构建模板及套件配置
     * @param icon 打包节点的可选图标设置
     * @return 保存的草稿
     */
    BuildPipelineDto create(String projectId,
        BuildPipelineDto request,
        BuildPackageIconDto icon);

    /**
     * 为公开源码工作流创建并批准只验证、不发布的平台内置修订。
     *
     * @param projectId 项目标识
     * @param actor 当前管理员
     * @return 禁止附加执行脚本的已批准修订
     */
    BuildPipelineDto approveVerification(String projectId, String actor);

    /**
     * 查询项目的流水线修订。
     *
     * @param projectId 项目标识
     * @return 近期修订
     */
    List<BuildPipelineDto> list(String projectId);

    /**
     * 确认指定的流水线修订可以用于构建。
     *
     * @param projectId 项目标识
     * @param id 修订标识
     * @param actor 当前管理员
     * @return 已审批修订
     */
    BuildPipelineDto approve(String projectId, String id, String actor);

    /**
     * 发布一份可供其他项目复用的构建配方。
     *
     * @param recipeKey 配方标识
     * @param projectId 来源项目
     * @param revisionId 已审批的来源修订
     * @param actor 当前管理员
     * @return 发布记录
     */
    BuildRecipeVersionDto publishRecipe(String recipeKey,
        String projectId,
        String revisionId,
        String actor);

    /**
     * 查询已发布的构建配方目录。
     *
     * @return 配方及版本记录
     */
    List<BuildRecipeVersionDto> listRecipes();

    /**
     * 读取已发布配方所固定的构建修订。
     *
     * @param recipeKey 配方标识
     * @param version 发布版本
     * @return 来源修订的配置
     */
    BuildPipelineDto recipeConfiguration(String recipeKey, int version);
}

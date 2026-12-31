package com.morningtider.spk.upstream.service;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.upstream.dto.RecipeGrantDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto.Reuse;

/**
 * 区分普通配方目录与已授权的整套配方复用。
 */
public interface RecipeGrantService {
    /**
     * 读取本项目发布的版本和授权范围。
     *
     * @param project 当前项目标识
     * @return 项目配方授权目录
     */
    RecipeGrantDto list(String project);
    /**
     * 只允许从已审批、已发布的固定版本创建授权。
     *
     * @param project 当前项目标识
     * @param request 已发布版本及目标范围
     * @param actor 管理员账号
     */
    void grant(String project, RecipeGrantDto.Request request, String actor);
    /**
     * 撤销后不得再用该授权创建接入流程。
     *
     * @param project 当前项目标识
     * @param id 记录标识
     */
    void revoke(String project, String id);
    /**
     * 核对当前项目及来源仓库，读取待复核的原始构建与服务约定。
     *
     * @param project 当前项目标识
     * @param id 记录标识
     * @return 已发布的精确来源修订
     */
    BuildPipelineDto preview(String project, String id);
    /**
     * 在最终启用事务里根据授权重新读取不可变配方，不接收浏览器改写的脚本。
     *
     * @param project 当前项目标识
     * @param reuse 授权标识与目标套件信息
     * @return 未审批的目标配方草稿
     */
    BuildPipelineDto bind(String project, Reuse reuse);
}

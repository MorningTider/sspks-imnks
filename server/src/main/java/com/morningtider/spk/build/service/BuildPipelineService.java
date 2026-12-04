package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildPipelineDto;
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
    BuildPipelineDto create(String projectId, BuildPipelineDto request);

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
}

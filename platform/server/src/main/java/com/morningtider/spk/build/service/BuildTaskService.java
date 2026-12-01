package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildTaskDto;
import java.util.List;

/**
 * 管理平台构建队列。
 */
public interface BuildTaskService {
    /**
     * 固定最近检测的候选与镜像，并将任务入队。
     *
     * @param projectId 已保存项目的标识
     * @param commitSha 管理员选择的完整提交标识
     * @param image 镜像摘要引用或完整本地镜像 ID
     * @return 新任务或同一组构建输入的已有任务
     */
    BuildTaskDto enqueue(String projectId, String commitSha, String image);

    /**
     * 查询最近的构建任务。
     *
     * @return 按入队时间倒序排列的任务
     */
    List<BuildTaskDto> recent();
}

package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildImageDto;
import java.util.List;
import java.util.Set;

/**
 * 管理固定镜像的缓存任务。
 */
public interface BuildImageService {
    /**
     * 查询部署启用的镜像仓库。
     *
     * @return 已启用的镜像仓库主机名
     */
    Set<String> registries();

    /**
     * 查询最近的缓存任务并更新过期状态。
     *
     * @return 近期缓存任务
     */
    List<BuildImageDto> recent();

    /**
     * 提交或重新准备固定摘要镜像。
     *
     * @param image 镜像仓库及摘要
     * @return 队列中的对应任务
     */
    BuildImageDto enqueue(String image);

    /**
     * 判断本机调度器是否有待领取的镜像缓存任务。
     *
     * @return 存在排队的镜像缓存任务
     */
    boolean hasQueued();

    /**
     * 领取待执行的镜像缓存任务。
     *
     * @return 镜像缓存租约，无可领取任务时为空
     */
    BuildImageDto.Claim claim();

    /**
     * 使用原租约保存执行端检查结果。
     *
     * @param id 任务标识
     * @param lease 租约标识
     * @param outcome 实际镜像标识或失败原因
     */
    void finish(String id, String lease, BuildImageDto.Outcome outcome);
}

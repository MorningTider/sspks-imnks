package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildImageDto;
import java.io.InputStream;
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
     * 检查在线仓库是否启用或本地归档是否可读，供预估与实际领取共用。
     *
     * @param image 镜像完整引用或本地镜像 ID
     * @return 当前允许预热该镜像时为真
     */
    boolean allowed(String image);

    /**
     * 查询最近的缓存任务并更新过期状态。
     *
     * @return 近期缓存任务
     */
    List<BuildImageDto> recent();

    /**
     * 提交或重新准备固定摘要镜像。
     *
     * @param image 含版本标签或摘要的镜像引用，或已上传的镜像 ID
     * @return 队列中的对应任务
     */
    default BuildImageDto enqueue(String image) {
        return enqueue(image, null);
    }

    /**
     * 为指定平台准备镜像，标签在排队前解析为固定摘要。
     *
     * @param image 含版本标签或摘要的镜像引用，或已上传的镜像 ID
     * @param targetPlatform 目标平台，留空沿用 linux/amd64
     * @return 已固定引用的缓存任务
     */
    BuildImageDto enqueue(String image, String targetPlatform);

    /**
     * 保存离线镜像归档，并按完整镜像 ID 入队。
     *
     * @param stream 上传流
     * @param size 压缩前归档的字节数
     * @param image 预期完整镜像 ID
     * @return 镜像准备任务
     */
    BuildImageDto importArchive(InputStream stream,
        long size,
        String image,
        String targetPlatform);

    /**
     * 判断本机调度器是否有待领取的镜像缓存任务。
     *
     * @return 存在排队的镜像缓存任务
     */
    boolean hasQueued();

    /**
     * 在已锁定的队列事务内清除失效的队首预热请求，无需先启动执行实例。
     *
     * @param offlineImages 是否支持离线镜像
     * @param targetPlatform 主机目标架构
     * @param now 调度时间
     * @return 已失效的请求数
     */
    int discardInvalid(boolean offlineImages, String targetPlatform, long now);

    /**
     * 领取待执行的镜像缓存任务。
     *
     * @param offlineImages 执行端是否支持读取离线归档
     * @param worker 已认证的执行节点账号
     * @return 镜像缓存租约，无可领取任务时为空
     */
    BuildImageDto.Claim claim(boolean offlineImages,
        String worker,
        String targetPlatform);

    /**
     * 使用原租约保存执行端检查结果。
     *
     * @param id 任务标识
     * @param lease 租约标识
     * @param outcome 实际镜像标识或失败原因
     */
    void finish(String id, String lease, BuildImageDto.Outcome outcome);
}

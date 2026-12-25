package com.morningtider.spk.preflight.service;

import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;

/**
 * 对照可见目录计算必需依赖、冲突和推荐项，明确区分事务外联网和事务内只读复核。
 */
public interface DependencyAvailabilityService {
    /**
     * 按设备当前清单和订阅分析，事务外按需刷新第三方目录。
     *
     * @param deviceId 在线设备标识
     * @param artifactId 候选制品
     * @return 当前设备的依赖可用性
     */
    DependencyAvailabilityDto inspect(String deviceId, String artifactId);

    /**
     * 按公开目录分析，事务外按需刷新第三方目录。
     *
     * @param artifactId 候选制品
     * @param firmware 目标系统版本
     * @param target 目标机型及架构
     * @return 公开发布的依赖可用性
     */
    DependencyAvailabilityDto evaluate(String artifactId,
        String firmware,
        DsmTarget target);

    /**
     * 在事务内按当前设备清单和有效供应范围复核，不发起网络请求。
     *
     * @param deviceId 在线设备标识
     * @param artifactId 候选制品
     * @return 当前设备的依赖可用性
     */
    DependencyAvailabilityDto inspectCached(String deviceId, String artifactId);

    /**
     * 在事务内按公开目录复核，不发起网络请求。
     *
     * @param artifactId 候选制品
     * @param firmware 目标系统版本
     * @param target 目标机型及架构
     * @return 公开发布的依赖可用性
     */
    DependencyAvailabilityDto evaluateCached(String artifactId,
        String firmware,
        DsmTarget target);

    /**
     * 发布事务内使用刚刚验过摘要的文件快照，重新读取依赖声明，不联网或重复计算候选摘要。
     *
     * @param file 来自 PackageStore.verifyFile 的当前候选快照
     * @param firmware 目标系统版本
     * @param target 目标机型及架构
     * @return 公开发布的依赖可用性
     */
    DependencyAvailabilityDto evaluateVerified(SpkFileVerification file,
        String firmware,
        DsmTarget target);
}

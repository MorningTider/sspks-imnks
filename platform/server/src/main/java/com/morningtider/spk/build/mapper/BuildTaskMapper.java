package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写构建任务。
 */
@Mapper
public interface BuildTaskMapper extends BaseMapper<BuildTaskDo> {
    /**
     * 查询任务及当前租约和固定构建输入。
     *
     * @param id 任务标识
     * @return 任务快照，不存在时返回空
     */
    BuildTaskDo findSnapshot(@Param("id") String id);

    void recordAutomaticTask(@Param("id") String id);

    void clearAutomaticTask(@Param("id") String id);

    /**
     * 保存任务固定的 SPK 版本。
     *
     * @param id 任务标识
     * @param version SPK 版本
     */
    void savePackageVersion(@Param("id") String id,
        @Param("version") String version);

    /**
     * 读取任务固定的 SPK 版本。
     *
     * @param id 任务标识
     * @return SPK 版本，无覆盖时返回空
     */
    String findPackageVersion(@Param("id") String id);

    /**
     * 将任务绑定到已审批的流水线修订。
     *
     * @param id 任务标识
     * @param revisionId 流水线修订标识
     */
    // prettier-ignore
    void bindPipeline(@Param("id") String id
            , @Param("revisionId") String revisionId);

    /**
     * 仅在没有有效运行租约时领取排队任务。
     *
     * @param id 任务标识
     * @param leaseId 新租约标识
     * @param until 新租约到期时间
     * @param now 当前时间戳（毫秒）
     * @return 更新的任务数
     */
    // prettier-ignore
    int claimQueued(@Param("id") String id
            , @Param("leaseId") String leaseId
            , @Param("until") long until
            , @Param("now") long now);

    /**
     * 查询最近的构建任务及其当前尝试的失败阶段。
     *
     * @param now 当前时间戳（毫秒）
     * @return 最近 50 条构建任务
     */
    List<BuildTaskDo> selectRecent(@Param("now") long now);

    /**
     * 保存本次构建尝试的失败阶段。
     *
     * @param id 任务标识
     * @param leaseId 尝试对应的租约标识
     * @param failureStage 失败阶段
     */
    // prettier-ignore
    void saveFailureStage(@Param("id") String id
            , @Param("leaseId") String leaseId
            , @Param("failureStage") String failureStage);

    /**
     * 查询产出指定安装包的成功任务。
     *
     * @param artifactId 安装包标识
     * @return 最近 50 条成功构建记录
     */
    List<BuildTaskDo> findByArtifact(@Param("artifactId") String artifactId);

    /**
     * 保存成功任务实际执行的配方摘要。
     *
     * @param id 任务标识
     * @param recipeSha256 配方 SHA-256
     */
    // prettier-ignore
    void saveRecipeDigest(@Param("id") String id
            , @Param("recipeSha256") String recipeSha256);

    /**
     * 固定任务拉取 Git 源码的凭证引用。
     *
     * @param id 任务标识
     * @param credentialId 凭证标识，公开 HTTPS 仓库可为空
     */
    void bindGitSource(@Param("id") String id,
        @Param("credentialId") String credentialId);

    /**
     * 查询任务入队时绑定的 Git 凭证。
     *
     * @param id 任务标识
     * @return 凭证引用
     */
    String findGitCredential(@Param("id") String id);

    /**
     * 查询同一项目的其他排队和有效租约任务。
     *
     * @param projectId 项目标识
     * @param id 排除的任务标识
     * @param now 当前毫秒时间
     * @return 其他任务及其流水线版本信息
     */
    List<BuildTaskDo> findActiveProjectTasks(@Param("projectId") String projectId,
        @Param("id") String id,
        @Param("now") long now);
    /**
     * 写入构建任务本次尝试的阶段时间线。
     *
     * @param id 任务标识
     * @param phases 本次尝试的阶段
     */
    void savePhases(@Param("id") String id,
        @Param("phases") List<BuildAttemptPhaseDto> phases);

    /**
     * 查询近期的尝试阶段。
     *
     * @param id 任务标识
     * @return 最近十次完整时间线
     */
    List<BuildAttemptPhaseDto> listPhases(@Param("id") String id);
    /**
     * 保存支持心跳的构建尝试的最长租期。
     *
     * @param id 任务标识
     * @param lease 租约标识
     * @param hardUntil 最迟到期时间
     */
    void startHeartbeat(@Param("id") String id,
        @Param("lease") String lease,
        @Param("hardUntil") long hardUntil);

    /**
     * 为仍有效的当前租约续期。
     *
     * @param id 任务标识
     * @param lease 当前租约
     * @param now 当前时间戳
     * @param until 本次期望到期时间
     * @return 更新的行数
     */
    int renewLease(@Param("id") String id,
        @Param("lease") String lease,
        @Param("now") long now,
        @Param("until") long until);

    /**
     * 记录刚续租的 Worker 心跳。
     *
     * @param id 任务标识
     * @param lease 当前租约
     * @param now 当前时间戳
     */
    void markHeartbeat(@Param("id") String id,
        @Param("lease") String lease,
        @Param("now") long now);
    /**
     * 记录本次尝试实际创建容器时的镜像。
     *
     * @param id 构建任务标识
     * @param lease 当前尝试的租约
     * @param imageId Docker 返回的镜像 ID
     * @param imagePlatform Docker 报告的镜像平台
     */
    void saveImageEvidence(@Param("id") String id,
        @Param("lease") String lease,
        @Param("imageId") String imageId,
        @Param("imagePlatform") String imagePlatform);
    /**
     * 保存构建尝试输出。
     *
     * @param id 任务标识
     * @param attempt 尝试标识
     * @param output 构建输出文本
     */
    void saveLog(@Param("id") String id,
        @Param("attempt") String attempt,
        @Param("output") String output);

    /**
     * 仅保留该任务最近十份输出。
     *
     * @param id 任务标识
     */
    void pruneLogs(@Param("id") String id);

    /**
     * 查询该任务最近的构建输出。
     *
     * @param id 任务标识
     * @return 从新到旧的输出
     */
    List<BuildAttemptLogDto> listLogs(@Param("id") String id);
}

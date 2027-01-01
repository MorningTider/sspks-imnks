package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.dto.BuildClaimTimingDto;
import com.morningtider.spk.build.dto.BuildHistoryDto;
import com.morningtider.spk.build.dto.BuildLiveOutput;
import com.morningtider.spk.build.dto.BuildLogMetrics;
import com.morningtider.spk.build.dto.BuildReleaseAssetDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.entity.BuildTaskDo;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写构建任务。
 */
@Mapper
public interface BuildTaskMapper extends BaseMapper<BuildTaskDo> {
    /** 本次 HTTP 领取已协商执行许可。 */
    void reserveExecution(@Param("attempt") String attempt);

    /** 在当前有效租约下仅允许一次放行。 */
    int grantExecution(@Param("id") String id,
        @Param("lease") String lease,
        @Param("now") long now);

    /** 读取准确尝试的待放行证据。旧版 Worker 缺少记录，不能补试。 */
    boolean executionPending(@Param("id") String id,
        @Param("attempt") String attempt);

    /** 包含此失败构建的运行与节点快照。 */
    record FailureRun(String id,
        String trigger,
        long createdAt,
        Long completedAt,
        boolean separateInput,
        int failures) {}

    /** 最多取两条，存在多个使用方时不推测补试额度。 */
    List<FailureRun> failureRuns(@Param("projectId") String projectId,
        @Param("id") String id);

    /** 保存任务的附件校验快照。 */
    void saveReleaseAsset(@Param("id") String id,
        @Param("asset") BuildReleaseAssetDto asset);

    /** 领取任务时读取固定的校验信息。 */
    List<BuildReleaseAssetDto> releaseAssets(@Param("id") String id);

    /** 在没有 Worker 轮询时也按排队时限和有效租约关闭过期任务。 */
    int expireTasks(@Param("now") long now, @Param("cutoff") long cutoff);

    /** 删除不再被其他步骤引用的已结束任务。 */
    int deleteFinished(@Param("id") String id,
        @Param("retainArtifact") boolean retainArtifact);

    /** 查找项目构建记录，后执行的节点先删除。 */
    List<String> findProjectHistoryIds(@Param("projectId") String projectId);

    /** 清除已删除任务的失败诊断。 */
    void deleteFailure(@Param("id") String id);

    /** 清除已删除任务的执行日志。 */
    void deleteLogs(@Param("id") String id);

    /** 清除已删除任务的阶段记录。 */
    void deletePhases(@Param("id") String id);

    /** 清除已删除任务的最后心跳。 */
    void deleteHeartbeat(@Param("id") String id);

    /** 按当前租约保存阶段和最新一段日志。 */
    void saveLiveOutput(@Param("id") String id,
        @Param("lease") String lease,
        @Param("phase") String phase,
        @Param("tail") String tail);

    /** 清除已结束任务的临时日志。 */
    void pruneLiveOutput();

    /** 读取指定租约的最新输出。 */
    BuildLiveOutput liveOutput(@Param("id") String id,
        @Param("lease") String lease);

    /** 清除已删除任务的镜像使用记录。 */
    void deleteImageEvidence(@Param("id") String id);

    /** 清除已删除任务的自动构建关联。 */
    void deleteAutomationRun(@Param("id") String id);

    /** 清除已删除任务的配方修复记录。 */
    void deleteRepairs(@Param("id") String id);
    /**
     * 查询任务及当前租约和固定构建输入。
     *
     * @param id 任务标识
     * @return 任务快照，不存在时返回空
     */
    BuildTaskDo findSnapshot(@Param("id") String id);

    /**
     * 仅使用项目、仓库、固定提交和凭证绑定均相符的报告。
     *
     * @param id 构建任务标识
     * @return 可用于该任务的分析报告，无匹配时为空
     */
    String matchingAnalysis(@Param("id") String id);

    /**
     * 保存新任务明确指定的应用版本。
     *
     * @param id 新任务标识
     * @param version 应用版本
     */
    void saveApplicationVersion(@Param("id") String id,
        @Param("version") String version);

    /**
     * 保存入队时已固定的执行平台。
     *
     * @param id 任务标识
     * @param platform 目标平台
     */
    void saveTarget(@Param("id") String id, @Param("platform") String platform);

    /**
     * 查询兼容当前 Worker 能力的最早排队任务。
     *
     * @return 可领取的任务，队列为空时返回空
     */
    BuildTaskDo selectClaimable(@Param("platformPipeline") boolean platformPipeline,
        @Param("spkVersionOverride") boolean spkVersionOverride,
        @Param("pipelineSchemaVersion") int pipelineSchemaVersion,
        @Param("upgradeHooks") boolean upgradeHooks,
        @Param("httpsGit") boolean httpsGit,
        @Param("composePipeline") boolean composePipeline,
        @Param("scriptTasks") boolean scriptTasks,
        @Param("scriptFileTransfers") boolean scriptFileTransfers,
        @Param("scriptValueTransfers") boolean scriptValueTransfers,
        @Param("platform") String platform);

    /** 按相同条件返回有限候选，避免单项重负载堵塞其他任务。 */
    List<BuildTaskDo> selectCandidates(@Param("platformPipeline") boolean platformPipeline,
        @Param("spkVersionOverride") boolean spkVersionOverride,
        @Param("pipelineSchemaVersion") int pipelineSchemaVersion,
        @Param("upgradeHooks") boolean upgradeHooks,
        @Param("httpsGit") boolean httpsGit,
        @Param("composePipeline") boolean composePipeline,
        @Param("scriptTasks") boolean scriptTasks,
        @Param("scriptFileTransfers") boolean scriptFileTransfers,
        @Param("scriptValueTransfers") boolean scriptValueTransfers,
        @Param("platform") String platform,
        @Param("acceptsSources") boolean acceptsSources,
        @Param("pythonWheels") boolean pythonWheels,
        @Param("pnpmRevisions") Set<String> pnpmRevisions,
        @Param("limit") int limit,
        @Param("offset") int offset);

    /** 读取任务固定的脚本配置。 */
    BuildScriptDto script(@Param("id") String id);

    /** 保存与队列任务对应的脚本。 */
    void saveScript(@Param("id") String id,
        @Param("script") BuildScriptDto script);

    void clearAutomaticTask(@Param("id") String id);

    /**
     * 以同一条更新语句限制全局并发，并保证每个账号仅持有一份活动租约。
     *
     * @param capacity 配置的全局并发上限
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
            , @Param("now") long now
            , @Param("capacity") int capacity);

    /** 记录本次领取的精确时间和实际工作端排队耗时。 */
    void saveClaimTiming(@Param("id") String id,
        @Param("attempt") String attempt,
        @Param("claimedAt") long claimedAt,
        @Param("queueMillis") long queueMillis);

    /** 固定领取时的预算及实际取源参数。 */
    void saveAttemptPolicy(@Param("attempt") String attempt,
        @Param("worker") String worker,
        @Param("revision") long revision,
        @Param("seconds") int seconds,
        @Param("hardUntil") long hardUntil,
        @Param("git") String git);

    /** 按当前尝试读取准确排队时间，旧尝试可能没有数据。 */
    BuildClaimTimingDto claimTiming(@Param("id") String id,
        @Param("attempt") String attempt);

    /**
     * 查询最近的构建任务及其当前尝试的失败阶段。
     *
     * @param now 当前时间戳（毫秒）
     * @return 最近 50 条构建任务
     */
    List<BuildTaskDo> selectRecent(@Param("now") long now);

    /**
     * 统计项目范围内的构建状态。
     *
     * @param projectId 可选项目筛选
     * @param now 用于识别过期租约的时间戳
     * @return 所有实际出现的状态及计数
     */
    List<BuildHistoryDto.StateCount> countHistoryStates(@Param("projectId") String projectId,
        @Param("now") long now);

    /**
     * 读取筛选后的历史任务分页。
     *
     * @param projectId 可选项目筛选
     * @param state 可选状态筛选
     * @param now 用于识别过期租约的时间戳
     * @param offset 上一页之前的记录数量
     * @param pageSize 每页的任务数量
     * @return 当前页任务
     */
    List<BuildTaskDo> selectHistory(@Param("projectId") String projectId,
        @Param("state") String state,
        @Param("now") long now,
        @Param("offset") long offset,
        @Param("pageSize") int pageSize);

    /**
     * 列出产生过构建任务的项目。
     *
     * @return 所有历史项目筛选项
     */
    List<BuildHistoryDto.Project> selectHistoryProjects();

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
    List<BuildAttemptPhaseDetailDto> listPhases(@Param("id") String id);

    /**
     * 检查入库产物对应的最后一次成功尝试是否完成项目测试和 SPK 静态校验。
     *
     * @param id 任务标识
     * @param artifactId 本次待发布的产物
     * @return 所有已配置测试步骤及静态校验均有通过记录
     */
    boolean passedReleaseChecks(@Param("id") String id,
        @Param("artifactId") String artifactId);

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
     * @param output 构建输出预览
     * @param archive 完整日志归档编码，可为空
     */
    void saveLog(@Param("id") String id,
        @Param("attempt") String attempt,
        @Param("output") String output,
        @Param("archive") String archive);

    /**
     * 按任务覆盖最后一次上报的预览统计。
     *
     * @param id 构建任务标识
     * @param metrics 本次预览统计
     */
    void saveLogMetrics(@Param("id") String id,
        @Param("metrics") BuildLogMetrics metrics);

    /**
     * 仅保留该任务最近十份输出。
     *
     * @param id 任务标识
     */
    void pruneLogs(@Param("id") String id);

    /**
     * 删除已超过保留期的构建输出，保留已有尝试记录。
     *
     * @param cutoff 由平台生成的 UTC 截止时间
     * @return 本轮删除的日志份数
     */
    int expireLogs(@Param("cutoff") String cutoff);

    /**
     * 查询该任务最近的构建输出。
     *
     * @param id 任务标识
     * @return 从新到旧的输出
     */
    List<BuildAttemptLogDto> listLogs(@Param("id") String id);

    /**
     * 只读取本次尝试的日志预览，排除其他尝试和完整归档。
     *
     * @param id 任务标识
     * @param attempt 尝试标识
     * @return 预览记录，无日志时为空
     */
    BuildAttemptLogDto attemptPreview(@Param("id") String id,
        @Param("attempt") String attempt);

    /**
     * 只查最后一次失败的阶段预览，不回退到旧日志。
     *
     * @param id 构建任务标识
     * @param stage 已保存的失败阶段
     * @param completedAt 历史节点完成时间，查询当前任务时为空
     * @return 与该失败对应的预览，证据不匹配时为空
     */
    BuildAttemptLogDto failurePreview(@Param("id") String id,
        @Param("stage") String stage,
        @Param("completedAt") Long completedAt);

    /**
     * 查询指定任务一次构建的日志归档。
     *
     * @param id 任务标识
     * @param attempt 尝试标识
     * @return 归档编码或 null
     */
    String findLogArchive(@Param("id") String id,
        @Param("attempt") String attempt);
}

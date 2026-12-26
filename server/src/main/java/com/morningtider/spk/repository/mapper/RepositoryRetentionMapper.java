package com.morningtider.spk.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.repository.entity.RetentionArtifactDo;
import com.morningtider.spk.repository.entity.RetentionPolicyDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读取待评估的公开安装包，并用条件更新领取定时任务及清理目标。
 */
@Mapper
public interface RepositoryRetentionMapper
    extends BaseMapper<RetentionPolicyDo>
{
    /**
     * 检查是否还有未清理的安装包。
     *
     * @param packageId 套件标识
     * @return 套件是否存在
     */
    boolean hasPackage(@Param("packageId") String packageId);

    /**
     * 查询已启用且到期的套件策略快照。
     *
     * @param now 当前 Unix 毫秒数
     * @return 按下次执行时间和套件标识排序的策略
     */
    List<RetentionPolicyDo> due(@Param("now") long now);

    /**
     * 保存指定套件的策略并递增修订号，不覆盖执行摘要。
     *
     * @param policy 新策略及下次调度时间
     */
    void savePolicy(RetentionPolicyDo policy);

    /**
     * 仅当策略及待执行时刻没有变化时领取任务。
     *
     * @param policy 已到期的策略快照
     * @param next 下次执行时刻
     * @return 领取成功时为一
     */
    int claimRun(@Param("policy") RetentionPolicyDo policy,
        @Param("next") long next);

    /**
     * 以原策略修订号领取手动任务，保留定时任务的到期时刻。
     *
     * @param policy 管理员确认的策略快照
     * @return 领取成功时为一
     */
    int claimManualRun(@Param("policy") RetentionPolicyDo policy);

    /**
     * 记录本次执行摘要。
     *
     * @param policy 领取成功后的套件策略
     * @param started 开始时间
     * @param deleted 成功清理的数量
     * @param failed 失败数量
     */
    void finishRun(@Param("policy") RetentionPolicyDo policy,
        @Param("started") String started,
        @Param("deleted") int deleted,
        @Param("failed") int failed);

    /**
     * 取公开历史足够多的套件及每个版本的引用情况。
     *
     * @param packageId 套件标识
     * @param retained 含最新版在内的保留版本总数
     * @param now 当前 Unix 毫秒数
     * @return 有发布记录的公开版本
     */
    List<RetentionArtifactDo> published(@Param("packageId") String packageId,
        @Param("retained") int retained,
        @Param("now") long now);

    /**
     * 复查策略、引用、发布时间和保留版本后，原子领取单个清理目标。
     *
     * @param artifact 预选的旧版本
     * @param retained 同目标仍须公开的较新版本标识
     * @param policy 领取成功后的套件策略
     * @param now 当前 Unix 毫秒数
     * @return 状态更新成功时为一
     */
    int claimPurge(@Param("artifact") RetentionArtifactDo artifact,
        @Param("retained") List<String> retained,
        @Param("policy") RetentionPolicyDo policy,
        @Param("now") long now);

    /**
     * 查找由此前公开版本清理任务领取但尚未删除完毕的安装包。
     *
     * @param policy 领取成功后的套件策略
     * @param artifactId 复核单个文件时传入其标识，批量查询传空
     * @param now 当前 Unix 毫秒数
     * @return 可继续清理的安装包标识
     */
    List<String> pending(@Param("policy") RetentionPolicyDo policy,
        @Param("artifactId") String artifactId,
        @Param("now") long now);
}

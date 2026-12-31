package com.morningtider.spk.verification.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.verification.dto.VerificationDto.Artifact;
import com.morningtider.spk.verification.entity.VerificationReportDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 验收策略、项目可用制品、运行报告及同修订计划复用。
 */
@Mapper
public interface VerificationMapper extends BaseMapper<VerificationReportDo> {
    /**
     * 项目存在时始终返回。未配置项目使用零修订。
     */
    record Policy(long revision, String json) {}

    /**
     * 检查项目存在并查询当前策略。
     *
     * @param project 项目标识
     * @return 生效策略，项目不存在时为空
     */
    Policy policy(@Param("project") String project);

    /**
     * 校验修订号并保存策略。
     *
     * @param project 项目标识
     * @param revision 原修订号
     * @param json 校验过的策略
     * @param actor 操作人
     * @param time 变更时间
     * @return 实际写入行数
     */
    int save(@Param("project") String project,
        @Param("revision") long revision,
        @Param("json") String json,
        @Param("actor") String actor,
        @Param("time") long time);

    /**
     * 查询由项目自身生成或验收且未清理的制品。
     *
     * @param project 项目标识
     * @param id 制品标识，空时查询最新制品
     * @return 匹配的制品摘要
     */
    Artifact artifact(@Param("project") String project, @Param("id") String id);

    /**
     * 读取近期验收结果。
     *
     * @param project 项目标识
     * @return 按启动时间倒序的验收报告
     */
    List<VerificationReportDo> reports(@Param("project") String project);

    /**
     * 仅在项目没有未过期的手工任务时登记新任务。
     *
     * @param row 新任务
     * @param cutoff 任务过期截止时间
     * @return 实际写入行数
     */
    int queue(@Param("row") VerificationReportDo row,
        @Param("cutoff") long cutoff);

    /**
     * 将实际执行的受信检查修订关联到本次报告。
     *
     * @param report 验收报告
     * @param packageId 套件标识
     * @param revision 执行时使用的审批修订
     */
    void pinBinding(@Param("report") String report,
        @Param("packageId") String packageId,
        @Param("revision") long revision);

    /**
     * 保存执行结论与诊断。
     *
     * @param row 验收报告
     * @return 实际更新行数
     */
    int finish(@Param("row") VerificationReportDo row);

    /**
     * 复用相同修订与证据下验收通过的检查。
     *
     * @param project 项目标识
     * @param revision 策略修订号
     * @param fingerprint 静态分析指纹
     * @return 可复用的生成检查，未命中时为空
     */
    String cached(@Param("project") String project,
        @Param("revision") long revision,
        @Param("fingerprint") String fingerprint);

    /**
     * 匹配当前修订、本次运行或子运行、制品及文件摘要，允许管理员在旧审批等待期间补验。
     *
     * @param runId 流水线运行标识
     * @param artifacts 相关制品
     * @param externalOnly 未在本机配置工具的远程构建部署
     * @return 是否有制品未通过复核
     */
    boolean blocked(@Param("runId") String runId,
        @Param("artifacts") List<String> artifacts,
        @Param("externalOnly") boolean externalOnly);

    /**
     * 读取与发布复核完全相同的最近一份报告，包含失败和未完成记录。
     *
     * @param runId 流水线运行标识
     * @param artifact 目标制品
     * @return 最近一次匹配的验收记录
     */
    VerificationReportDo releaseReport(@Param("runId") String runId,
        @Param("artifact") String artifact);
}

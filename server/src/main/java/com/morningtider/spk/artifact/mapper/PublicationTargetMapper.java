package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.artifact.entity.PublicationTargetDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 读取和维护构建、第三方同步两类自动发布规则的设备条件。 */
@Mapper
public interface PublicationTargetMapper {
    /** 查询项目自动发布条件。 */
    PublicationTargetDo build(@Param("project") String project);

    /** 查询第三方源规则的自动发布条件。 */
    PublicationTargetDo external(@Param("rule") String rule);

    /** 固定项目的设备和验收条件。 */
    int saveBuild(@Param("project") String project,
        @Param("target") PublicationTargetDo target);

    /** 关闭自动发布时解除项目绑定。 */
    int clearBuild(@Param("project") String project);

    /** 固定第三方源的设备和验收条件。 */
    int saveExternal(@Param("rule") String rule,
        @Param("target") PublicationTargetDo target);

    /** 返回当前制品在指定设备、架构和固件上的最新实机结果。 */
    String latestResult(@Param("artifact") String artifact,
        @Param("sha256") String sha256,
        @Param("target") PublicationTargetDo target);
}

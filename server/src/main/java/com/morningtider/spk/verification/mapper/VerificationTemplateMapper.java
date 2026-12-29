package com.morningtider.spk.verification.mapper;

import com.morningtider.spk.verification.dto.VerificationTemplateDto.History;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 验收模板使用复合主键保存不可变正文，项目版本与模板版本独立递增。
 */
@Mapper
public interface VerificationTemplateMapper {
    /** 模板版本及可选正文。 */
    record Template(String id,
        long revision,
        String name,
        String actor,
        long createdAt,
        String approvedBy,
        Long approvedAt,
        boolean composite,
        String json) {}

    /**
     * 列出所有版本的元数据，按最近修改时间排列。
     *
     * @return 不含策略正文的模板列表
     */
    List<Template> list();

    /**
     * 按唯一标识与修订读取完整策略。
     *
     * @param id 模板标识
     * @param revision 修订号
     * @return 版本快照
     */
    Template find(@Param("id") String id, @Param("revision") long revision);

    /**
     * 最新修订未被并发更新时追加新草稿。
     *
     * @param row 包含目标修订号的草稿
     * @return 新增记录数
     */
    int append(@Param("row") Template row);

    /**
     * 仅允许审批当前修订一次。
     *
     * @param id 模板标识
     * @param revision 当前草稿修订
     * @param actor 审批人
     * @param time 操作时间
     * @return 审批行数
     */
    int approve(@Param("id") String id,
        @Param("revision") long revision,
        @Param("actor") String actor,
        @Param("time") long time);

    /**
     * 保存项目本次实际生效的配置，附上可选的来源版本。
     *
     * @param project 项目标识
     * @param source 已审批的来源模板或空值
     * @return 新增记录数
     */
    int capture(@Param("project") String project,
        @Param("source") Reference source);

    /**
     * 查询项目策略版本，旧项目只能读取迁移时保留的版本。
     *
     * @param project 项目标识
     * @return 项目快照摘要
     */
    List<History> history(@Param("project") String project);

    /**
     * 只从指定项目读取历史配置。
     *
     * @param project 项目标识
     * @param revision 项目修订
     * @return 独立快照
     */
    String snapshot(@Param("project") String project,
        @Param("revision") long revision);
}
